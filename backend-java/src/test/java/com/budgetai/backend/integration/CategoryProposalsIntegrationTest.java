package com.budgetai.backend.integration;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.CategoryProposalService;
import com.budgetai.backend.service.CategoryProposalService.Approval;
import com.budgetai.backend.service.CategoryProposalService.Proposal;
import com.budgetai.backend.service.CategoryProposalService.Result;
import com.budgetai.backend.service.CategoryProposalTools;
import com.budgetai.backend.service.InvalidInputException;
import com.budgetai.backend.support.FakeChatModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** L'agent que proposa categories: no toca res fins que es confirma, i llavors només l'aprovat. */
class CategoryProposalsIntegrationTest extends AbstractIntegrationTest {

    /** El que respon el model després de mirar els moviments: cada test hi posa el seu. */
    private static Supplier<String> finalAnswer = () -> "[]";

    @TestConfiguration
    static class Models {
        @Bean
        FakeChatModel chatModel() {
            return new FakeChatModel(prompt -> FakeChatModel.toolResultIn(prompt).isEmpty()
                    ? AssistantMessage.builder().content("").toolCalls(List.of(
                            new AssistantMessage.ToolCall("crida-1", "function", "uncategorizedTransactions", "{}"))).build()
                    : new AssistantMessage(finalAnswer.get()));
        }
    }

    @Autowired private CategoryProposalService proposals;
    @Autowired private CategoryProposalTools tools;
    @Autowired private FakeChatModel chatModel;
    @Autowired private TransactionRepository transactions;
    @Autowired private CategoryRepository categories;
    @Autowired private JdbcTemplate jdbc;

    private Category other;
    private Category groceries;
    private Long market;
    private Long unknown;

    @BeforeEach
    void setUp() {
        emptyDatabase(jdbc);
        chatModel.prompts().clear();
        other = categories.save(new Category("Altres"));
        Category block = categories.save(new Category("Gast mensual"));
        groceries = new Category("Supermercat");
        groceries.setParentId(block.getId());
        groceries = categories.save(groceries);
        market = save("COMPRA MERCADONA 123", other);
        unknown = save("REBUT 9987", null);
        save("MERCADONA BARCELONA", groceries);
    }

    private Long save(String concept, Category category) {
        Transaction transaction = new Transaction();
        transaction.setType("EXPENSE");
        transaction.setAmount(new BigDecimal("20.00"));
        transaction.setDate(LocalDate.of(2026, 9, 3));
        transaction.setOriginalConcept(concept);
        transaction.setCategory(category);
        return transactions.save(transaction).getId();
    }

    private String categoryOf(Long id) {
        return transactions.findById(id).orElseThrow().getCategoria();
    }

    @Test
    @DisplayName("Proposar no canvia res; confirmar aplica només les aprovades")
    void nothingChangesUntilConfirmed() {
        finalAnswer = () -> """
                [{"transactionId": %d, "category": "Supermercat", "reason": "És un Mercadona"},
                 {"transactionId": %d, "category": "Supermercat", "reason": "Potser"}]""".formatted(market, unknown);

        List<Proposal> proposed = proposals.propose("ca").orElseThrow();

        assertThat(proposed).extracting(proposal -> proposal.transaction().getId()).containsExactly(market, unknown);
        assertThat(categoryOf(market)).isEqualTo("Altres");
        assertThat(FakeChatModel.toolResultIn(chatModel.prompts().get(1)))
                .contains("COMPRA MERCADONA 123", "REBUT 9987").doesNotContain("MERCADONA BARCELONA");

        assertThat(proposals.confirm(List.of(new Approval(market, "Supermercat")))).isEqualTo(new Result(1, 0));

        assertThat(categoryOf(market)).isEqualTo("Supermercat");
        assertThat(categoryOf(unknown)).isEqualTo("Altres");
    }

    @Test
    @DisplayName("El que s'inventa el model no surt: un moviment que no toca, una categoria que no hi és, un grup")
    void inventedProposalsAreDropped() {
        finalAnswer = () -> """
                [{"transactionId": 999999, "category": "Supermercat", "reason": ""},
                 {"transactionId": %1$d, "category": "Criptomonedes", "reason": ""},
                 {"transactionId": %1$d, "category": "Gast mensual", "reason": ""},
                 {"transactionId": %1$d, "category": "Supermercat", "reason": "La bona"},
                 {"transactionId": %1$d, "category": "Supermercat", "reason": "Repetida"}]""".formatted(market);

        assertThat(proposals.propose("ca").orElseThrow()).extracting(Proposal::reason).containsExactly("La bona");
    }

    @Test
    @DisplayName("Un moviment classificat mentrestant no es trepitja; amb una categoria dolenta no se n'aplica cap")
    void confirmChecksAgain() {
        Transaction changed = transactions.findById(market).orElseThrow();
        changed.setCategory(groceries);
        transactions.save(changed);

        assertThat(proposals.confirm(List.of(new Approval(market, "Altres"), new Approval(unknown, "Supermercat"))))
                .isEqualTo(new Result(1, 1));
        assertThat(categoryOf(market)).isEqualTo("Supermercat");

        Long another = save("ALTRA COSA", other);
        assertThatThrownBy(() -> proposals.confirm(
                List.of(new Approval(another, "Supermercat"), new Approval(another, "Gast mensual"))))
                .isInstanceOf(InvalidInputException.class);
        assertThat(categoryOf(another)).isEqualTo("Altres");
        assertThatThrownBy(() -> proposals.confirm(List.of())).isInstanceOf(InvalidInputException.class);
    }

    @Test
    @DisplayName("L'agent pot mirar què s'ha fet altres vegades, i només tria categories que es poden fer servir")
    void toolsShowWhatTheUserDidBefore() {
        assertThat(tools.previousCategories("mercadona")).singleElement().satisfies(use -> {
            assertThat(use.category()).isEqualTo("Supermercat");
            assertThat(use.transactions()).isEqualTo(1);
        });
        assertThat(tools.availableCategories()).containsExactly("Supermercat");
    }

    @Test
    @DisplayName("Sense res per classificar no es crida el model")
    void nothingToClassify() {
        transactions.deleteAll();

        assertThat(proposals.propose("ca").orElseThrow()).isEmpty();
        assertThat(chatModel.prompts()).isEmpty();
    }
}
