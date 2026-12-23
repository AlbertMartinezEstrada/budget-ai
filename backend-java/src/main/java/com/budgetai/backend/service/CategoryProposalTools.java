package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.repository.TransactionRepository.CategoryUse;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * El que l'agent pot mirar per proposar categories. Només llegeix: qui les desa
 * és CategoryProposalService, amb les que aprova l'usuari.
 */
@Component
public class CategoryProposalTools {

    /** On van a parar els moviments que ningú ha classificat. */
    static final String UNCATEGORIZED = Category.UNCATEGORIZED;

    /** Quants moviments es miren cada vegada. Els que quedin surten a la tanda següent. */
    static final int MAX_TRANSACTIONS = 40;
    private static final int MAX_USES = 5;

    private final TransactionRepository transactions;
    private final CategoryHierarchyService hierarchy;
    private final CategoryRepository categories;

    public CategoryProposalTools(TransactionRepository transactions, CategoryHierarchyService hierarchy,
                                 CategoryRepository categories) {
        this.transactions = transactions;
        this.hierarchy = hierarchy;
        this.categories = categories;
    }

    public record UncategorizedTransaction(Long transactionId, LocalDate date, String type, BigDecimal amount,
                                           String company, String concept, String description) {}

    @Tool(description = """
            Els moviments sense categoria, del més nou al més antic: identificador, data, tipus (EXPENSE, \
            despesa, o INCOME, ingrés), import, empresa, concepte del banc i descripció.""")
    @Transactional(readOnly = true)
    public List<UncategorizedTransaction> uncategorizedTransactions() {
        return pending().stream().map(transaction -> new UncategorizedTransaction(
                transaction.getId(), transaction.getDate(), transaction.getType(), transaction.getAmount(),
                transaction.getEmpresa(), transaction.getOriginalConcept(), transaction.getShortDescription()))
                .toList();
    }

    @Tool(description = "Les categories que es poden triar, amb el nom exacte.")
    @Transactional(readOnly = true)
    public List<String> availableCategories() {
        CategoryHierarchyService.Tree tree = hierarchy.loadTree();
        return categories.findAll().stream()
                .filter(category -> !tree.isGroup(category.getId()))
                .map(category -> category.getName())
                .filter(name -> !UNCATEGORIZED.equals(name))
                .sorted()
                .toList();
    }

    @Tool(description = """
            Quines categories tenen els altres moviments d'una empresa o amb un text al concepte, i quants n'hi ha \
            de cada una. Serveix per fer el mateix que l'usuari ja ha fet altres vegades.""")
    @Transactional(readOnly = true)
    public List<CategoryUse> previousCategories(
            @ToolParam(description = "El nom de l'empresa, o una part. Exemple: mercadona") String company) {
        if (company == null || company.isBlank()) throw new IllegalArgumentException("Falta el nom de l'empresa.");
        return transactions.findCategoriesUsedFor(company.strip(), UNCATEGORIZED, PageRequest.of(0, MAX_USES));
    }

    List<Transaction> pending() {
        return transactions.findUncategorized(UNCATEGORIZED, PageRequest.of(0, MAX_TRANSACTIONS));
    }
}
