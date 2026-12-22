package com.budgetai.backend.integration;

import com.budgetai.backend.service.ExpenseTools;
import com.budgetai.backend.service.ExpenseTools.CategoryAmount;
import com.budgetai.backend.service.ExpenseTools.LatestTransaction;
import com.budgetai.backend.service.ExpenseTools.MonthlySpending;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Les respostes que espera EvaluationTest són les que donen les eines. Sense
 * clau: si això falla, el que està malament és la bateria i no el model.
 */
@Import(SampleStatement.class)
class SampleStatementIntegrationTest extends AbstractIntegrationTest {

    @Autowired private SampleStatement statement;
    @Autowired private ExpenseTools tools;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws IOException {
        emptyDatabase(jdbc);
        statement.load();
    }

    @Test
    @DisplayName("Les eines donen les xifres de la bateria")
    void toolsGiveTheExpectedFigures() {
        MonthlySpending february = tools.spentByCategory("2026-02", null);

        assertThat(february.total()).isEqualByComparingTo("270.79");
        assertThat(february.categories()).extracting(CategoryAmount::category)
                .containsExactly("Compres", "Gasolina", "Supermercat", "Restaurants", "Subscripcions");
        assertThat(tools.spentByCategory("2026-02", "Supermercat").total()).isEqualByComparingTo("45.30");
        assertThat(tools.spentByCategory("2026-01", null).total()).isEqualByComparingTo("0");
        assertThat(tools.latestTransactions(20)).hasSize(7).extracting(LatestTransaction::company)
                .startsWith("Netflix").contains("Marta", "Joan");
    }
}
