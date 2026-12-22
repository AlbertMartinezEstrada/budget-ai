package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.repository.TransactionPartRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.ExpenseTools.CategoryAmount;
import com.budgetai.backend.service.ExpenseTools.MonthlySpending;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Les eines de l'assistent, cridades directament. */
class ExpenseToolsTest {

    private final AnalyticsService analytics = mock(AnalyticsService.class);
    private final CategoryHierarchyService hierarchy = mock(CategoryHierarchyService.class);
    private final TransactionRepository transactions = mock(TransactionRepository.class);
    private final ExpenseTools tools =
            new ExpenseTools(analytics, hierarchy, transactions, mock(TransactionPartRepository.class));

    /** Oci té dues fulles, Restaurants i Cafès; el supermercat no és a cap bloc. */
    @BeforeEach
    void setUp() {
        when(hierarchy.loadTree()).thenReturn(CategoryHierarchyService.treeOf(List.of(
                category(1L, "Oci", null), category(2L, "Restaurants", 1L), category(3L, "Cafès", 1L),
                category(4L, "Supermercat", null))));
        when(analytics.getCategoryBreakdown(2026, 9)).thenReturn(List.of(
                spent("Supermercat", "200.10"), spent("Restaurants", "84.30"), spent("Cafès", "12.20")));
    }

    private static Category category(Long id, String name, Long parentId) {
        Category category = new Category(name);
        category.setId(id);
        category.setParentId(parentId);
        return category;
    }

    private static Map<String, Object> spent(String category, String total) {
        return Map.of("category", category, "total", new BigDecimal(total));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Cafès", "cafes", " CAFÈS "})
    @DisplayName("Una categoria es troba sense mirar majúscules, accents ni espais")
    void findsTheCategory(String name) {
        assertThat(tools.spentByCategory("2026-09", name)).isEqualTo(new MonthlySpending("2026-09",
                new BigDecimal("12.20"), List.of(new CategoryAmount("Cafès", new BigDecimal("12.20")))));
    }

    @Test
    @DisplayName("Un bloc suma les seves fulles")
    void aBlockAddsUpItsLeaves() {
        MonthlySpending leisure = tools.spentByCategory("2026-09", "oci");

        assertThat(leisure.total()).isEqualByComparingTo("96.50");
        assertThat(leisure.categories()).extracting(CategoryAmount::category).containsExactly("Restaurants", "Cafès");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("Sense categoria surten totes, amb el total fet")
    void withoutCategoryReturnsAll(String category) {
        MonthlySpending all = tools.spentByCategory("2026-09", category);

        assertThat(all.total()).isEqualByComparingTo("296.60");
        assertThat(all.categories()).hasSize(3);
    }

    @Test
    @DisplayName("Un mes sense despesa en una categoria que existeix és un zero, no un error")
    void nothingSpentIsZero() {
        assertThat(tools.spentByCategory("2026-08", "Restaurants").total()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("Una categoria que no existeix diu quines hi ha, perquè el model ho pugui corregir")
    void unknownCategoryListsTheOnesThatExist() {
        assertThatThrownBy(() -> tools.spentByCategory("2026-09", "Bars"))
                .hasMessageContaining("Bars").hasMessageContaining("Cafès, Oci, Restaurants, Supermercat");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"setembre", "2026-13", "09/2026"})
    @DisplayName("Un mes que no és AAAA-MM diu quin format s'espera")
    void wrongMonthSaysTheFormat(String month) {
        assertThatThrownBy(() -> tools.spentByCategory(month, null)).hasMessageContaining("AAAA-MM");
    }

    @Test
    @DisplayName("No es poden demanar més de 20 moviments de cop, ni menys d'un")
    void countIsLimited() {
        when(transactions.findAll(any(Pageable.class))).thenReturn(Page.empty());

        tools.latestTransactions(500);
        tools.latestTransactions(0);

        verify(transactions).findAll(argThat((Pageable page) -> page != null && page.getPageSize() == 20));
        verify(transactions).findAll(argThat((Pageable page) -> page != null && page.getPageSize() == 1));
    }

    @Test
    @DisplayName("El model en veu dues, amb la descripció que li diu quan fer-les servir")
    void theModelSeesBothTools() {
        assertThat(Arrays.stream(ToolCallbacks.from(tools)).map(tool -> tool.getToolDefinition().name()))
                .containsExactlyInAnyOrder("spentByCategory", "latestTransactions");
        assertThat(ToolCallbacks.from(tools)).allSatisfy(
                tool -> assertThat(tool.getToolDefinition().description()).hasSizeGreaterThan(60));
    }
}
