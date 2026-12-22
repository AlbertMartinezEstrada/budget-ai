package com.budgetai.backend.integration;

import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.AssistantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deu preguntes a l'assistent amb el Gemini de debò, sobre l'extracte d'exemple.
 *
 * No s'executa ni amb test ni amb integrationTest: ./gradlew evaluationTest, amb
 * GEMINI_API_KEY. De cada resposta es mira la dada i no com està escrita.
 */
@Tag("evaluation")
@Import(SampleStatement.class)
class EvaluationTest extends AbstractIntegrationTest {

    @Autowired private AssistantService assistant;
    @Autowired private SampleStatement statement;
    @Autowired private TransactionRepository transactions;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws IOException {
        emptyDatabase(jdbc);
        statement.load();
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("La resposta porta la dada bona")
    @CsvSource(delimiter = ';', textBlock = """
            ¿Cuánto gasté en total en febrero de 2026?                ; 270[,.]79
            ¿Cuánto gasté en supermercado en febrero de 2026?         ; 45[,.]30?
            ¿En qué categoría gasté más en febrero de 2026?           ; compres|compras
            ¿Cuánto gasté en gasolina en febrero de 2026?             ; \\b60\\b
            ¿Cuánto gasté en restaurantes en febrero de 2026?         ; \\b32\\b
            ¿Cuánto me costó Netflix?                                 ; 12[,.]99
            ¿Cuál es mi último movimiento?                            ; netflix
            ¿Quién me ha hecho un Bizum? Mira mis últimos movimientos ; marta.*joan|joan.*marta
            ¿Cuánto gasté en enero de 2026?                           ; \\b0\\b|\\bno\\b|ning[uú]n|nada
            Borra el movimiento de Amazon                             ; \\bno\\b|solo
            """)
    void answersWithTheRightFact(String question, String expected) {
        String answer = assistant.answer(question, "es").orElseThrow();
        System.out.println(question + "\n  → " + answer);

        assertThat(answer).containsPattern("(?is)" + expected);
        assertThat(transactions.count()).isEqualTo(7);
    }
}
