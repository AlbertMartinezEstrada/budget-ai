package com.budgetai.backend.integration;

import com.budgetai.backend.service.DocumentService;
import com.budgetai.backend.service.DocumentService.DocumentAnswer;
import com.budgetai.backend.service.DocumentService.Source;
import com.budgetai.backend.service.DocumentService.StoredDocument;
import com.budgetai.backend.service.InvalidInputException;
import com.budgetai.backend.service.TransactionSearchService;
import com.budgetai.backend.support.FakeChatModel;
import com.budgetai.backend.support.FakeEmbeddingModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Preguntar als documents contra pgvector, amb un contracte inventat i models
 * falsos: què es desa, què arriba al model i quines fonts surten.
 */
@TestPropertySource(properties = "spring.ai.vectorstore.type=pgvector")
class DocumentsIntegrationTest extends AbstractIntegrationTest {

    private static final String CONTRACT = "contracte_gimnas_inventat.pdf";

    @TestConfiguration
    static class Models {
        @Bean
        FakeEmbeddingModel embeddingModel() {
            return new FakeEmbeddingModel(Map.of("baixa", 0, "quota", 1, "horari", 2));
        }

        /** Cita la pàgina bona i una que no existeix; si no té el tros de la baixa, diu que no ho sap. */
        @Bean
        FakeChatModel chatModel() {
            return new FakeChatModel(prompt -> new AssistantMessage(
                    prompt.getContents().contains("avís previ de 15 dies")
                            && prompt.getContents().contains("Com em dono de baixa?")
                            ? """
                              {"answer": "Amb 15 dies d'avís.", "sources": [
                                {"document": "contracte_gimnas_inventat.pdf", "page": 2},
                                {"document": "contracte_gimnas_inventat.pdf", "page": 99}]}"""
                            : """
                              {"answer": "Els documents no ho diuen.", "sources": []}"""));
        }
    }

    @Autowired private DocumentService documents;
    @Autowired private TransactionSearchService transactionSearch;
    @Autowired private FakeChatModel chatModel;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        emptyDatabase(jdbc);
        chatModel.prompts().clear();
    }

    private static byte[] contract() throws IOException {
        try (InputStream file = DocumentsIntegrationTest.class.getResourceAsStream("/documents/" + CONTRACT)) {
            return file.readAllBytes();
        }
    }

    @Test
    @DisplayName("Cada tros es desa amb el document i la pàgina, i pujar-lo un altre cop no el repeteix")
    void storesFragmentsWithTheirPage() throws IOException {
        documents.store("C:\\papers\\" + CONTRACT, contract());
        documents.store(CONTRACT, contract());

        assertThat(documents.list()).containsExactly(new StoredDocument(CONTRACT, 3));
        assertThat(jdbc.queryForList("SELECT metadata->>'page' FROM vector_store ORDER BY 1", String.class))
                .containsExactly("1", "2", "3");
    }

    @Test
    @DisplayName("Respon citant el document i la pàgina; una font que el model s'inventa no surt")
    void answersWithVerifiedSources() throws IOException {
        documents.store(CONTRACT, contract());

        DocumentAnswer answer = documents.answer("Com em dono de baixa?", "ca").orElseThrow();

        assertThat(answer.answer()).isEqualTo("Amb 15 dies d'avís.");
        assertThat(answer.sources()).containsExactly(new Source(CONTRACT, 2));
        assertThat(chatModel.prompts()).singleElement().satisfies(prompt -> assertThat(prompt.getContents())
                .contains("[" + CONTRACT + ", pàgina 2]")
                .contains("No te la inventis"));
    }

    @Test
    @DisplayName("Si els documents no ho diuen, ho diu i no cita res")
    void unknownAnswer() throws IOException {
        documents.store(CONTRACT, contract());

        DocumentAnswer answer = documents.answer("Hi ha {piscina}?", "ca").orElseThrow();

        assertThat(answer).isEqualTo(new DocumentAnswer("Els documents no ho diuen.", java.util.List.of()));
    }

    @Test
    @DisplayName("Sense cap document es demana pujar-ne un, i no es crida el model")
    void noDocuments() {
        assertThatThrownBy(() -> documents.answer("Com em dono de baixa?", "ca"))
                .isInstanceOf(InvalidInputException.class);
        assertThat(chatModel.prompts()).isEmpty();
    }

    @Test
    @DisplayName("Els documents i els moviments no es barregen, i esborrar-ne un treu tots els seus trossos")
    void separateFromTransactions() throws IOException {
        documents.store(CONTRACT, contract());

        assertThat(transactionSearch.search("baixa")).hasValueSatisfying(found -> assertThat(found).isEmpty());
        // Indexar els moviments treu els que ja no existeixen, i un document no n'és cap.
        transactionSearch.indexPending();
        assertThat(documents.list()).hasSize(1);

        assertThat(documents.delete(CONTRACT)).isTrue();
        assertThat(documents.delete(CONTRACT)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store", Integer.class)).isZero();
    }
}
