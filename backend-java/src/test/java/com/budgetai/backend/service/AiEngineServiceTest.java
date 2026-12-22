package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.support.FakeChatModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * El punt delicat d'aquest servei és que la resposta de la IA no ha de poder
 * corrompre les dades del banc.
 *
 * La versió antiga aparellava per posició i, si les mides no coincidien,
 * retornava les transaccions inventades per la IA: sense hash de verificació,
 * sense tipus i amb l'import que ella hagués dit. Això es desava tal qual.
 */
class AiEngineServiceTest {

    private static final String GROCERIES = "Menjar i supermercat";

    private static Transaction original(String concept, String amount) {
        Transaction transaction = new Transaction();
        transaction.setOriginalConcept(concept);
        transaction.setAmount(new BigDecimal(amount));
        transaction.setDate(LocalDate.of(2026, 2, 15));
        transaction.setType("EXPENSE");
        transaction.setVerificationHash("hash-" + concept);
        return transaction;
    }

    /** Un servei amb una sola categoria. */
    private static AiEngineService serviceWith(ChatModel chatModel) {
        Category groceries = new Category();
        groceries.setId(1L);
        groceries.setName(GROCERIES);
        Map<Long, List<Category>> childrenByParent = new HashMap<>();
        childrenByParent.put(null, List.of(groceries));
        return serviceWith(chatModel, new CategoryHierarchyService.Tree(Map.of(1L, groceries), childrenByParent));
    }

    private static AiEngineService serviceWith(ChatModel chatModel, CategoryHierarchyService.Tree tree) {
        CategoryHierarchyService hierarchy = mock(CategoryHierarchyService.class);
        when(hierarchy.loadTree()).thenReturn(tree);
        return new AiEngineService(hierarchy, FakeChatModel.provide(chatModel));
    }

    /** El que ve del banc, tal com era. */
    private static void assertBankDataUntouched(Transaction transaction, String concept, String amount) {
        assertThat(transaction.getAmount()).isEqualByComparingTo(amount);
        assertThat(transaction.getDate()).isEqualTo(LocalDate.of(2026, 2, 15));
        assertThat(transaction.getType()).isEqualTo("EXPENSE");
        assertThat(transaction.getVerificationHash()).isEqualTo("hash-" + concept);
    }

    @Test
    @DisplayName("Sense model (sense clau) es retornen els moviments originals intactes")
    void withoutModelReturnsOriginals() {
        List<Transaction> result = serviceWith(null).classifyTransactions(List.of(original("CONDIS", "45.30")));

        assertThat(result).hasSize(1);
        assertBankDataUntouched(result.get(0), "CONDIS", "45.30");
        assertThat(result.get(0).getCategoryName()).isNull();
    }

    @Test
    @DisplayName("Una llista buida no crida la IA i retorna una llista buida")
    void emptyListShortCircuits() {
        FakeChatModel model = FakeChatModel.answering("[]");

        assertThat(serviceWith(model).classifyTransactions(List.of())).isEmpty();
        assertThat(serviceWith(model).classifyTransactions(null)).isEmpty();
        assertThat(model.prompts()).isEmpty();
    }

    @Test
    @DisplayName("Sense categories no es crida la IA: se les inventaria")
    void withoutCategoriesTheModelIsNotCalled() {
        FakeChatModel model = FakeChatModel.answering("[]");
        CategoryHierarchyService.Tree noCategories =
                new CategoryHierarchyService.Tree(Map.of(), new HashMap<>());

        serviceWith(model, noCategories).classifyTransactions(List.of(original("CONDIS", "45.30")));

        assertThat(model.prompts()).isEmpty();
    }

    @Test
    @DisplayName("La IA només decideix empresa, categoria i descripció, encara que enviï més camps")
    void aiCannotOverrideFinancialFields() {
        // La IA intenta canviar l'import, la data i el tipus.
        FakeChatModel model = FakeChatModel.answering("""
                [{"companyName":"Condis","category":"Menjar i supermercat","shortDescription":"Compra setmanal",
                  "confidence":0.95,"cost":999.99,"date":"2020-01-01","type":"INCOME"}]
                """);

        Transaction transaction = serviceWith(model)
                .classifyTransactions(List.of(original("CONDIS", "45.30"))).get(0);

        assertThat(transaction.getCompanyName()).isEqualTo("Condis");
        assertThat(transaction.getCategoryName()).isEqualTo(GROCERIES);
        assertThat(transaction.getShortDescription()).isEqualTo("Compra setmanal");
        assertThat(transaction.getDoubtfulCategory()).isFalse();
        assertBankDataUntouched(transaction, "CONDIS", "45.30");
    }

    @Test
    @DisplayName("Si la IA retorna un nombre de files diferent, es descarta la classificació")
    void sizeMismatchDiscardsAiOutput() {
        FakeChatModel model = FakeChatModel.answering("""
                [{"companyName":"Condis","category":"Menjar i supermercat","shortDescription":"Compra","confidence":1}]
                """);

        List<Transaction> result = serviceWith(model).classifyTransactions(
                List.of(original("CONDIS", "45.30"), original("BENZINERA", "60.00")));

        assertThat(result).hasSize(2);
        assertBankDataUntouched(result.get(0), "CONDIS", "45.30");
        assertBankDataUntouched(result.get(1), "BENZINERA", "60.00");
        assertThat(result).allMatch(transaction -> transaction.getCategoryName() == null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"això no és JSON", "", "[null]", "{\"companyName\":\"Condis\"}", "[1]"})
    @DisplayName("Una resposta que no serveix deixa els moviments com estaven")
    void uselessAnswerKeepsOriginals(String answer) {
        List<Transaction> result = serviceWith(FakeChatModel.answering(answer))
                .classifyTransactions(List.of(original("CONDIS", "45.30")));

        assertThat(result).hasSize(1);
        assertBankDataUntouched(result.get(0), "CONDIS", "45.30");
        assertThat(result.get(0).getVerificationHash()).isEqualTo("hash-CONDIS");
    }

    @Test
    @DisplayName("Si el model falla, la importació continua amb els moviments tal com eren")
    void modelFailureKeepsTheImportGoing() {
        Transaction movement = original("CONDIS", "45.30");

        List<Transaction> result = serviceWith(FakeChatModel.failing("503 del servidor"))
                .classifyTransactions(List.of(movement));

        assertThat(result).containsExactly(movement);
        assertThat(movement.getCategoryName()).isNull();
    }

    @Test
    @DisplayName("La resposta pot venir embolcallada en un bloc de codi markdown")
    void stripsMarkdownFence() {
        FakeChatModel model = FakeChatModel.answering("""
                ```json
                [{"companyName":"Condis","category":"Menjar i supermercat","shortDescription":"Compra","confidence":1}]
                ```
                """);

        List<Transaction> result = serviceWith(model).classifyTransactions(List.of(original("CONDIS", "45.30")));

        assertThat(result.get(0).getCompanyName()).isEqualTo("Condis");
    }

    @Test
    @DisplayName("Amb poca confiança, la categoria queda marcada per revisar; si no en diu, no")
    void lowConfidenceIsMarked() {
        FakeChatModel model = FakeChatModel.answering("""
                [{"companyName":"Condis","category":"Menjar i supermercat","shortDescription":"","confidence":0.3},
                 {"companyName":"Bar","category":"Menjar i supermercat","shortDescription":"","confidence":0.6},
                 {"category":"Menjar i supermercat"}]
                """);

        List<Transaction> result = serviceWith(model).classifyTransactions(
                List.of(original("CONDIS", "45.30"), original("BAR", "3.20"), original("???", "1.00")));

        assertThat(result).extracting(Transaction::getDoubtfulCategory).containsExactly(true, false, false);
        assertThat(result.get(2).getCompanyName()).isEqualTo(Transaction.UNKNOWN_COMPANY);
    }

    @Test
    @DisplayName("El prompt porta les categories i els moviments, i una clau al concepte no el tomba")
    void promptCarriesCategoriesAndMovements() {
        FakeChatModel model = FakeChatModel.answering("[]");

        serviceWith(model).classifyTransactions(List.of(original("PAGAMENT {REF:12} <x>", "45.30")));

        assertThat(model.prompts()).hasSize(1);
        assertThat(model.prompts().get(0).getContents())
                .contains(GROCERIES, "PAGAMENT {REF:12} <x>", "45.30")
                // L'esquema, que hi afegeix Spring AI.
                .contains("shortDescription", "confidence");
    }
}
