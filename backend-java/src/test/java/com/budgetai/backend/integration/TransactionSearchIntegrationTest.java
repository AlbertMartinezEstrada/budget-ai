package com.budgetai.backend.integration;

import com.budgetai.backend.controller.TransactionController;
import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.AccountRepository;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.InvalidInputException;
import com.budgetai.backend.service.TransactionSearchService;
import com.budgetai.backend.service.TransactionSearchService.SimilarTransaction;
import com.budgetai.backend.support.FakeEmbeddingModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * La cerca per significat contra un PostgreSQL amb pgvector i un model
 * d'embeddings fals: el que es prova és què s'indexa, quan, i què es troba.
 */
@TestPropertySource(properties = "spring.ai.vectorstore.type=pgvector")
class TransactionSearchIntegrationTest extends AbstractIntegrationTest {

    private static final int FOOD = 0;
    private static final int TRANSPORT = 1;

    @TestConfiguration
    static class Embeddings {
        @Bean
        FakeEmbeddingModel embeddingModel() {
            return new FakeEmbeddingModel(Map.of("sopar", FOOD, "restaurant", FOOD, "pizzeria", FOOD,
                    "tren", TRANSPORT, "bitllet", TRANSPORT));
        }
    }

    @Autowired private TransactionSearchService search;
    @Autowired private EmbeddingModel embeddingModel;
    @Autowired private TransactionController controller;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        emptyDatabase(jdbc);
        categoryRepository.save(new Category("Altres"));
        Account account = new Account();
        account.setName("Compte Principal");
        account.setType("CORRIENTE");
        account.setCurrentBalance(new BigDecimal("1000.00"));
        accountRepository.save(account);
    }

    private static Transaction transaction(String company, int day) {
        Transaction transaction = new Transaction();
        transaction.setType("EXPENSE");
        transaction.setAmount(new BigDecimal("20.00"));
        transaction.setDate(LocalDate.of(2026, 9, day));
        transaction.setCategoryName("Altres");
        transaction.setCompanyName(company);
        transaction.setOriginalConcept("Compra " + company);
        return transaction;
    }

    private Long save(String company, int day) {
        return (Long) ((Map<?, ?>) controller.createTransaction(transaction(company, day)).getBody()).get("id");
    }

    private List<String> companiesFound(String text) {
        return search.search(text).orElseThrow().stream()
                .map(similar -> similar.transaction().getEmpresa()).toList();
    }

    private void awaitIndexed(int count) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store", Integer.class)).isEqualTo(count));
    }

    @Test
    @DisplayName("«sopar amb amics» troba el restaurant, que no comparteix cap paraula, i no el tren")
    void findsByMeaning() {
        Long restaurant = save("Restaurant La Tasca", 3);
        save("Tren Rodalies", 4);
        search.indexPending();

        List<SimilarTransaction> found = search.search("sopar amb amics").orElseThrow();

        assertThat(found).singleElement().satisfies(similar -> {
            assertThat(similar.transaction().getId()).isEqualTo(restaurant);
            assertThat(similar.similarity()).isGreaterThan(0.9);
        });
        assertThat(companiesFound("una cosa que no hi té res a veure")).isEmpty();
    }

    @Test
    @DisplayName("En confirmar una importació, els moviments s'indexen sols un cop desats")
    void importedTransactionsAreIndexed() {
        controller.confirmUpload(List.of(transaction("Restaurant La Tasca", 3), transaction("Tren Rodalies", 4)));

        awaitIndexed(2);
        assertThat(companiesFound("bitllet")).containsExactly("Tren Rodalies");
    }

    @Test
    @DisplayName("Els que ja hi eren s'indexen un sol cop: tornar-hi no demana res al model")
    void backfillsOnce() {
        for (int day = 1; day <= 3; day++) transactionRepository.save(transaction("Pizzeria " + day, day));

        assertThat(search.indexPending()).isEqualTo(3);
        int requested = ((FakeEmbeddingModel) embeddingModel).embeddedTexts().size();
        assertThat(search.indexPending()).isZero();
        assertThat(((FakeEmbeddingModel) embeddingModel).embeddedTexts()).hasSize(requested);
    }

    @Test
    @DisplayName("Un moviment editat es torna a indexar sense quedar repetit, i un d'esborrat desapareix")
    void followsEditsAndDeletes() {
        Long edited = save("Pizzeria", 3);
        awaitIndexed(1);

        Transaction changes = new Transaction();
        changes.setCompanyName("Tren Rodalies");
        changes.setOriginalConcept(null);
        controller.updateTransaction(edited, changes);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(
                jdbc.queryForList("SELECT content FROM vector_store", String.class))
                .containsExactly("Compra Pizzeria · Tren Rodalies"));

        controller.deleteTransaction(edited, false);
        awaitIndexed(0);
        assertThat(companiesFound("bitllet")).isEmpty();
    }

    @Test
    @DisplayName("Com a molt deu resultats, i un text buit o massa llarg es rebutja sense cridar el model")
    void limits() {
        for (int day = 1; day <= 12; day++) transactionRepository.save(transaction("Restaurant " + day, day));
        search.indexPending();

        assertThat(companiesFound("sopar")).hasSize(10);
        assertThatThrownBy(() -> search.search("  ")).isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> search.search("a".repeat(201))).isInstanceOf(InvalidInputException.class);
    }
}
