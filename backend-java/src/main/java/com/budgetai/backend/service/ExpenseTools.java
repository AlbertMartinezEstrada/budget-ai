package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.TransactionPartRepository;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * El que l'assistent pot consultar de les despeses. Només llegeix.
 *
 * El model només veu la description de cada @Tool i el que torna: les xifres
 * surten dels mateixos serveis que les pantalles, i no les calcula ell.
 *
 * Si el paràmetre no és bo, l'excepció arriba al model amb el seu missatge i pot
 * tornar-ho a provar: per això diu què s'esperava.
 */
@Component
public class ExpenseTools {

    static final int MAX_TRANSACTIONS = 20;

    private final AnalyticsService analytics;
    private final CategoryHierarchyService hierarchy;
    private final TransactionRepository transactions;
    private final TransactionPartRepository parts;

    public ExpenseTools(AnalyticsService analytics, CategoryHierarchyService hierarchy,
                        TransactionRepository transactions, TransactionPartRepository parts) {
        this.analytics = analytics;
        this.hierarchy = hierarchy;
        this.transactions = transactions;
        this.parts = parts;
    }

    public record CategoryAmount(String category, BigDecimal amount) {}

    /** @param total la suma de categories: la fa el backend perquè el model no hagi de sumar */
    public record MonthlySpending(String month, BigDecimal total, List<CategoryAmount> categories) {}

    /** @param type EXPENSE o INCOME; l'import va sempre en positiu */
    public record LatestTransaction(LocalDate date, String type, BigDecimal amount, String company,
                                    String description, List<String> categories) {}

    @Tool(description = """
            Quant s'ha gastat en un mes, en una categoria o en totes, en la moneda de l'usuari. \
            Torna el total i l'import de cada categoria, de més a menys. Per saber en què s'ha gastat més, \
            no indiquis cap categoria. Per a diversos mesos, crida-la una vegada per mes.""")
    @Transactional(readOnly = true)
    public MonthlySpending spentByCategory(
            @ToolParam(description = "El mes, amb el format AAAA-MM. Exemple: 2026-09") String month,
            @ToolParam(required = false, description = """
                    El nom d'una categoria o d'un bloc de categories. Si no existeix, l'error diu quines hi ha.""")
            String category) {
        YearMonth period = monthOf(month);
        List<CategoryAmount> spent = analytics.getCategoryBreakdown(period.getYear(), period.getMonthValue()).stream()
                .map(item -> new CategoryAmount((String) item.get("category"), (BigDecimal) item.get("total")))
                .toList();

        if (category != null && !category.isBlank()) {
            Set<String> chosen = leafNamesOf(category);
            spent = spent.stream().filter(item -> chosen.contains(item.category())).toList();
        }
        BigDecimal total = spent.stream().map(CategoryAmount::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new MonthlySpending(period.toString(), total, spent);
    }

    @Tool(description = """
            Els últims moviments desats, del més nou al més antic: data, tipus (EXPENSE, despesa, o INCOME, \
            ingrés), import, empresa, descripció i categories.""")
    @Transactional(readOnly = true)
    public List<LatestTransaction> latestTransactions(
            @ToolParam(description = "Quants moviments, d'1 a 20") int count) {
        int size = Math.clamp(count, 1, MAX_TRANSACTIONS);
        List<Transaction> latest = transactions.findAll(
                PageRequest.of(0, size, Sort.by(Sort.Direction.DESC, "date", "id"))).getContent();
        // Un de dividit no té categoria pròpia: la porta cada part.
        Map<Long, List<String>> categoriesById = TransactionLines.expand(latest,
                        parts.findByTransactions(latest.stream().map(Transaction::getId).toList()))
                .stream()
                .filter(line -> line.category() != null)
                .collect(Collectors.groupingBy(line -> line.transaction().getId(),
                        Collectors.mapping(line -> line.category().getName(),
                                Collectors.collectingAndThen(Collectors.toCollection(LinkedHashSet::new), List::copyOf))));
        return latest.stream().map(transaction -> new LatestTransaction(
                transaction.getDate(), transaction.getType(), transaction.getAmount(), transaction.getEmpresa(),
                transaction.getShortDescription(),
                categoriesById.getOrDefault(transaction.getId(), List.of()))).toList();
    }

    private static YearMonth monthOf(String month) {
        try {
            return YearMonth.parse(month == null ? "" : month.strip());
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("El mes ha de tenir el format AAAA-MM, per exemple 2026-09.", exception);
        }
    }

    /** Els noms de les fulles d'una categoria o d'un bloc, sense mirar majúscules ni accents. */
    private Set<String> leafNamesOf(String name) {
        CategoryHierarchyService.Tree tree = hierarchy.loadTree();
        String wanted = simplified(name);
        Set<String> leaves = tree.byId().values().stream()
                .filter(category -> simplified(category.getName()).equals(wanted))
                .flatMap(category -> tree.leavesOf(category.getId()).stream())
                .map(Category::getName)
                .collect(Collectors.toSet());
        if (leaves.isEmpty()) {
            String available = tree.byId().values().stream().map(Category::getName).sorted()
                    .collect(Collectors.joining(", "));
            throw new IllegalArgumentException("No hi ha cap categoria «" + name + "». N'hi ha aquestes: " + available);
        }
        return leaves;
    }

    private static String simplified(String text) {
        return Normalizer.normalize(text.strip(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT);
    }
}
