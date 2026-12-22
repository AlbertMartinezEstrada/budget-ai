package com.budgetai.backend.integration;

import com.budgetai.backend.controller.AnalyticsController;
import com.budgetai.backend.controller.TransactionController;
import com.budgetai.backend.model.Account;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.model.TransactionPart;
import com.budgetai.backend.repository.AccountRepository;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.ExpenseTools;
import com.budgetai.backend.service.ExpenseTools.CategoryAmount;
import com.budgetai.backend.service.ExpenseTools.LatestTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El que l'assistent diu que s'ha gastat ha de ser el que surt a la pantalla:
 * les mateixes xifres que /analytics/category-breakdown, amb un moviment dividit
 * pel mig, que és el que una suma feta a part comptaria malament.
 */
class ExpenseToolsIntegrationTest extends AbstractIntegrationTest {

    @Autowired private ExpenseTools expenseTools;
    @Autowired private AnalyticsController analyticsController;
    @Autowired private TransactionController transactionController;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private CategoryRepository categoryRepository;

    private Long groceriesId;
    private Long restaurantsId;

    @BeforeEach
    void setUp() {
        transactionRepository.deleteAll();
        accountRepository.deleteAll();
        categoryRepository.deleteAll();

        categoryRepository.save(new Category("Altres"));
        groceriesId = categoryRepository.save(new Category("Supermercat")).getId();
        restaurantsId = categoryRepository.save(new Category("Restaurants")).getId();
        Account account = new Account();
        account.setName("Compte Principal");
        account.setType("CORRIENTE");
        account.setCurrentBalance(new BigDecimal("1000.00"));
        accountRepository.save(account);

        create("45.30", 5, "Supermercat", "Botiga");
        create("18.00", 12, "Restaurants", "Cal Pep");
        Long mixed = create("60.00", 20, "Supermercat", "Centre comercial");
        transactionController.replaceParts(mixed, List.of(part("40.00", groceriesId), part("20.00", restaurantsId)));
    }

    private Long create(String amount, int day, String category, String company) {
        Transaction transaction = new Transaction();
        transaction.setType("EXPENSE");
        transaction.setAmount(new BigDecimal(amount));
        transaction.setDate(LocalDate.of(2026, 9, day));
        transaction.setCategoryName(category);
        transaction.setCompanyName(company);
        return (Long) ((Map<?, ?>) transactionController.createTransaction(transaction).getBody()).get("id");
    }

    private static TransactionPart part(String amount, Long categoryId) {
        TransactionPart part = new TransactionPart();
        part.setAmount(new BigDecimal(amount));
        Category reference = new Category();
        reference.setId(categoryId);
        part.setCategory(reference);
        return part;
    }

    @Test
    @DisplayName("Els imports quadren amb /analytics/category-breakdown")
    void amountsMatchTheScreen() {
        Map<String, BigDecimal> onScreen = analyticsController.getCategoryBreakdown(2026, 9).stream()
                .collect(Collectors.toMap(item -> (String) item.get("category"), item -> (BigDecimal) item.get("total")));

        ExpenseTools.MonthlySpending fromTool = expenseTools.spentByCategory("2026-09", null);

        assertThat(fromTool.categories().stream().collect(Collectors.toMap(CategoryAmount::category, CategoryAmount::amount)))
                .isEqualTo(onScreen);
        assertThat(fromTool.total()).isEqualByComparingTo("123.30");
        assertThat(expenseTools.spentByCategory("2026-09", "restaurants").total()).isEqualByComparingTo("38.00");
    }

    @Test
    @DisplayName("Els últims moviments, del més nou al més antic; el dividit diu les categories de les parts")
    void latestFirstWithCategories() {
        List<LatestTransaction> latest = expenseTools.latestTransactions(2);

        assertThat(latest).extracting(LatestTransaction::company).containsExactly("Centre comercial", "Cal Pep");
        assertThat(latest.get(0).categories()).containsExactly("Supermercat", "Restaurants");
        assertThat(latest.get(1).categories()).containsExactly("Restaurants");
        assertThat(latest.get(1).amount()).isEqualByComparingTo("18.00");
    }
}
