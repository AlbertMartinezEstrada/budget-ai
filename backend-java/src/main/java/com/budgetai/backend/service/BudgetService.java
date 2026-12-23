package com.budgetai.backend.service;

import com.budgetai.backend.model.Budget;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.MonthlyIncome;
import com.budgetai.backend.model.RecurringTransaction;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.BudgetRepository;
import com.budgetai.backend.repository.RecurringTransactionRepository;
import com.budgetai.backend.service.TransactionLines.Line;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

@Service
public class BudgetService {

    @Autowired
    private BudgetRepository budgetRepository;

    @Autowired
    private RecurringTransactionRepository recurringTransactionRepository;

    @Autowired
    private CategoryHierarchyService hierarchyService;

    @Autowired
    private IncomeBaseService incomeBaseService;

    @Autowired
    private DebtService debtService;

    @Autowired
    private TransactionLines transactionLines;

    // El gasto acumulat es calcula sempre. Abans només s'omplia a
    // getActiveBudgetsForDate, de manera que el llistat general enviava
    // "gasto_actual" a null i la barra de progrés sortia sempre al 0%.
    public List<Budget> getAllBudgets() {
        return withCurrentSpent(budgetRepository.findAll());
    }

    public List<Budget> getActiveBudgets() {
        return withCurrentSpent(budgetRepository.findByActiveTrue());
    }

    private List<Budget> withCurrentSpent(List<Budget> budgets) {
        for (Budget budget : budgets) {
            budget.setCurrentSpent(calculateCurrentSpent(budget));
        }
        return budgets;
    }

    public List<Budget> getActiveBudgetsForDate(LocalDate date) {
        List<Budget> budgets = budgetRepository.findActiveBudgetsForDate(date);

        // Calcular el gasto actual para cada presupuesto
        for (Budget budget : budgets) {
            budget.setCurrentSpent(calculateCurrentSpent(budget));
        }

        return budgets;
    }

    public Optional<Budget> getBudgetById(Long id) {
        return budgetRepository.findById(id);
    }

    @Transactional
    public Budget createBudget(Budget budget) {
        requireOrderedPeriod(budget);
        requirePercentageInRange(budget.getPercentage());
        requireNotRepeated(budget);
        return budgetRepository.save(budget);
    }

    @Transactional
    public Budget updateBudget(Long id, Budget updatedBudget) {
        return budgetRepository.findById(id)
                // Actualització parcial: un camp absent no ha de esborrar el valor desat.
                .map(budget -> {
                    // Només es comprova si canvia de lloc: qui ja tingui dues
                    // assignacions repetides ha de poder corregir-ne l'import.
                    boolean moved = isMoved(budget, updatedBudget);
                    if (updatedBudget.getCategory() != null) budget.setCategory(updatedBudget.getCategory());
                    if (updatedBudget.getLimitAmount() != null) budget.setLimitAmount(updatedBudget.getLimitAmount());
                    // Un percentatge negatiu vol dir "treu-me'l": és el conveni per
                    // distingir-ho de "no l'he enviat" en una actualització parcial.
                    if (updatedBudget.getPercentage() != null) {
                        if (updatedBudget.getPercentage().signum() >= 0) {
                            requirePercentageInRange(updatedBudget.getPercentage());
                        }
                        budget.setPercentage(updatedBudget.getPercentage().signum() < 0
                                ? null : updatedBudget.getPercentage());
                    }
                    if (updatedBudget.getPeriodStart() != null) budget.setPeriodStart(updatedBudget.getPeriodStart());
                    if (updatedBudget.getPeriodEnd() != null) budget.setPeriodEnd(updatedBudget.getPeriodEnd());
                    if (updatedBudget.getActive() != null) budget.setActive(updatedBudget.getActive());
                    requireOrderedPeriod(budget);
                    if (moved) requireNotRepeated(budget);
                    return budgetRepository.save(budget);
                })
                .orElseThrow(() -> new NotFoundException("not-found.budget", id));
    }

    private static void requirePercentageInRange(BigDecimal percentage) {
        if (percentage != null
                && (percentage.signum() < 0 || percentage.compareTo(BigDecimal.valueOf(100)) > 0)) {
            throw new InvalidInputException("budgets.percent-range");
        }
    }

    /** Un període que acaba abans de començar no cobreix cap dia i no comptava enlloc. */
    private static void requireOrderedPeriod(Budget budget) {
        if (budget.getPeriodStart() != null && budget.getPeriodEnd() != null
                && budget.getPeriodEnd().isBefore(budget.getPeriodStart())) {
            throw new InvalidInputException("budgets.period-reversed");
        }
    }

    private static boolean isMoved(Budget stored, Budget changes) {
        boolean otherCategory = changes.getCategory() != null && (stored.getCategory() == null
                || !Objects.equals(stored.getCategory().getId(), changes.getCategory().getId()));
        return otherCategory
                || (changes.getPeriodStart() != null && !changes.getPeriodStart().equals(stored.getPeriodStart()))
                || (changes.getPeriodEnd() != null && !changes.getPeriodEnd().equals(stored.getPeriodEnd()))
                || (Boolean.TRUE.equals(changes.getActive()) && !Boolean.TRUE.equals(stored.getActive()));
    }

    /**
     * Una categoria no pot tenir dues assignacions per als mateixos mesos.
     *
     * Els imports que solapen un mes se sumen a propòsit (un d'anual i un de
     * mensual), però repetir el mateix període era sempre un descuit: 250 € i
     * després 260 € donaven 510 €, i la pantalla només en deixava editar un.
     *
     * Es comparen els mesos i no els dies perquè acabar el 30 o el 31 no en fa
     * una altra assignació. Dues meitats d'un mes que no es toquen sí que hi caben.
     */
    private void requireNotRepeated(Budget budget) {
        if (budget.getCategory() == null || budget.getPeriodStart() == null || budget.getPeriodEnd() == null) return;
        if (Boolean.FALSE.equals(budget.getActive())) return;

        activeBudgetsOverlapping(budget.getPeriodStart(), budget.getPeriodEnd()).stream()
                .filter(stored -> !stored.getId().equals(budget.getId()))
                .filter(stored -> stored.getCategory().getId().equals(budget.getCategory().getId()))
                .filter(stored -> YearMonth.from(stored.getPeriodStart()).equals(YearMonth.from(budget.getPeriodStart()))
                        && YearMonth.from(stored.getPeriodEnd()).equals(YearMonth.from(budget.getPeriodEnd())))
                .findFirst()
                .ifPresent(stored -> {
                    throw new InvalidInputException("budgets.repeated", "category", stored.getCategory().getName());
                });
    }

    @Transactional
    public void deleteBudget(Long id) {
        budgetRepository.deleteById(id);
    }

    /**
     * Duplica al mes indicat les assignacions vigents del mes anterior.
     *
     * Les categories que ja tenen assignació al mes destí no es toquen: la
     * còpia no ha de trepitjar el que l'usuari ja hagi decidit per aquest mes.
     * Per això es pot cridar dues vegades sense duplicar res.
     *
     * Es copia el percentatge tal com estava; l'import es recalcula sol sobre
     * el bot del mes nou, que és tot el sentit de repartir per percentatges.
     *
     * Les fulles que tenen un recurrent vigent al mes destí no es copien: el
     * seu import ja surt del recurrent, i un canvi fet a mà en un mes només ha
     * de valer per a aquell mes. Copiar-lo l'arrossegaria als següents. Val
     * per a qualsevol fulla, no només les fixes: el recurrent de la llum també
     * fa de plantilla.
     */
    @Transactional
    public Map<String, Object> copyFromPreviousMonth(int year, int month) {
        YearMonth target = YearMonth.of(year, month);
        YearMonth source = target.minusMonths(1);

        Set<Long> alreadySet = new HashSet<>();
        for (Budget budget : activeBudgetsOverlapping(target.atDay(1), target.atEndOfMonth())) {
            alreadySet.add(budget.getCategory().getId());
        }

        Set<Long> withRecurring = activeRecurringByCategory(target.atDay(1), target.atEndOfMonth()).keySet();

        int copied = 0;
        for (Budget origin : activeBudgetsOverlapping(source.atDay(1), source.atEndOfMonth())) {
            if (withRecurring.contains(origin.getCategory().getId())) continue;
            if (!alreadySet.add(origin.getCategory().getId())) continue;

            Budget copy = new Budget();
            copy.setCategory(origin.getCategory());
            copy.setLimitAmount(origin.getLimitAmount());
            copy.setPercentage(origin.getPercentage());
            copy.setPeriodStart(target.atDay(1));
            copy.setPeriodEnd(target.atEndOfMonth());
            copy.setActive(true);
            budgetRepository.save(copy);
            copied++;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("origen", source.toString());
        result.put("desti", target.toString());
        result.put("copiats", copied);
        return result;
    }

    /**
     * Un canvi de pla per a una categoria: un import o un percentatge, mai
     * tots dos.
     */
    public record BudgetChange(@JsonProperty("categoria_id") Long categoryId,
                               @JsonProperty("import") BigDecimal amount,
                               @JsonProperty("percentatge") BigDecimal percentage) {}

    /**
     * Aplica uns canvis de pla a un mes: les propostes de l'anàlisi per al mes
     * que ve.
     *
     * Primer copia el pla del mes anterior (copyFromPreviousMonth, que no
     * trepitja el que ja hi hagi), i després hi posa els canvis. Sense la
     * còpia, el mes que ve tindria els blocs canviats i res més. Tot en una
     * transacció: o s'aplica sencer o no s'aplica res.
     *
     * Un pla per percentatge es queda per percentatge si el canvi ho és. Una
     * categoria que té un pressupost més llarg que el mes (trimestral, anual)
     * no es toca: els imports que solapen un mes se sumen, i es comptaria
     * dues vegades. Es retorna a omesos.
     */
    @Transactional
    public Map<String, Object> applyChanges(YearMonth target, List<BudgetChange> changes) {
        if (target == null) throw new InvalidInputException("budgets.apply-no-month");
        if (changes == null || changes.isEmpty()) throw new InvalidInputException("budgets.apply-no-changes");

        CategoryHierarchyService.Tree tree = hierarchyService.loadTree();
        for (BudgetChange change : changes) {
            if (change.categoryId() == null || !tree.byId().containsKey(change.categoryId())) {
                throw new NotFoundException("not-found.category", change.categoryId());
            }
            if ((change.amount() == null) == (change.percentage() == null)) {
                throw new InvalidInputException("budgets.amount-or-percent");
            }
            if (change.amount() != null && change.amount().signum() < 0) {
                throw new InvalidInputException("budgets.negative-plan");
            }
            requirePercentageInRange(change.percentage());
        }

        Map<String, Object> copy = copyFromPreviousMonth(target.getYear(), target.getMonthValue());

        int applied = 0;
        List<String> skipped = new ArrayList<>();
        for (BudgetChange change : changes) {
            Category category = tree.byId().get(change.categoryId());
            Optional<Budget> existing = monthlyBudgetOf(category, target);
            if (existing.isEmpty() && coveredByLongerBudget(category, target)) {
                skipped.add(category.getName());
                continue;
            }
            Budget budget = existing.orElseGet(() -> {
                Budget created = new Budget();
                created.setCategory(category);
                created.setPeriodStart(target.atDay(1));
                created.setPeriodEnd(target.atEndOfMonth());
                created.setActive(true);
                return created;
            });
            if (change.amount() != null) {
                budget.setLimitAmount(change.amount());
                budget.setPercentage(null);
            } else {
                // La columna de l'import no pot ser nul·la; amb percentatge no es fa servir.
                if (budget.getLimitAmount() == null) budget.setLimitAmount(BigDecimal.ZERO);
                budget.setPercentage(change.percentage());
            }
            budgetRepository.save(budget);
            applied++;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("periode", target.toString());
        result.put("copiats", copy.get("copiats"));
        result.put("aplicats", applied);
        result.put("omesos", skipped);
        return result;
    }

    // ============ EL SOU DE REFERÈNCIA I LA NÒMINA ============
    //
    // Són la mateixa xifra vista des de dos llocs. El sou de referència només
    // mana quan la secció d'ingressos és buida; en quant la nòmina té una
    // previsió, el que es reparteix surt d'allà. Si no estan lligats, fixar el
    // sou no feia res visible en quant hi havia un bloc d'ingressos, i calia
    // teclejar la mateixa xifra dues vegades.

    /** Noms que es reconeixen com la fulla de la nòmina, sense accents ni majúscules. */
    private static final Set<String> PAYROLL_NAMES = Set.of("nomina", "sou", "salari", "sueldo", "salario");

    /**
     * Desa el sou d'un mes i en fa la previsió de la nòmina d'aquell mes.
     *
     * Transaccional perquè són dues escriptures que han d'anar juntes: un
     * sou desat sense la nòmina tornaria a deixar-los desquadrats.
     */
    @Transactional
    public MonthlyIncome setMonthlySalary(String period, BigDecimal amount, String notes) {
        MonthlyIncome saved = incomeBaseService.saveOverride(period, amount, notes);
        YearMonth month = YearMonth.parse(period);
        payrollLeaf().ifPresent(payroll -> setPayrollForecast(payroll, month, amount));
        return saved;
    }

    /**
     * Esborra el sou d'un mes i, si la previsió de la nòmina era la que hi
     * havia posat el sou, també.
     *
     * Si l'usuari després l'ha canviat a mà, la seva xifra es queda: és una
     * decisió explícita i no s'ha de perdre per treure el sou.
     */
    @Transactional
    public void clearMonthlySalary(String period) {
        YearMonth month = YearMonth.parse(period);
        IncomeBaseService.Base before = incomeBaseService.resolve(month);
        BigDecimal previous = before.origin() == IncomeBaseService.Origin.MES ? before.amount() : null;
        incomeBaseService.deleteOverride(period);
        if (previous == null) return;

        payrollLeaf().flatMap(payroll -> monthlyBudgetOf(payroll, month))
                .filter(budget -> budget.getPercentage() == null
                        && budget.getLimitAmount() != null
                        && budget.getLimitAmount().compareTo(previous) == 0)
                .ifPresent(budgetRepository::delete);
    }

    /** La fulla de la nòmina dins la secció d'ingressos, si n'hi ha. */
    private Optional<Category> payrollLeaf() {
        CategoryHierarchyService.Tree tree = hierarchyService.loadTree();
        for (Category root : tree.roots()) {
            if (!SECTION_INCOME.equals(tree.sectionOfRoot(root))) continue;
            for (Category leaf : tree.leavesOf(root.getId())) {
                if (PAYROLL_NAMES.contains(normalize(leaf.getName()))) return Optional.of(leaf);
            }
        }
        return Optional.empty();
    }

    private static String normalize(String name) {
        if (name == null) return "";
        return java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    /**
     * Fixa la previsió de la nòmina d'un mes a un import exacte.
     *
     * Si ja hi ha un pressupost més llarg que cobreix el mes (trimestral,
     * anual), no es toca ni se n'afegeix cap: els imports que solapen un mes
     * se sumen, i la nòmina es comptaria dues vegades.
     */
    private void setPayrollForecast(Category payroll, YearMonth month, BigDecimal amount) {
        Optional<Budget> existing = monthlyBudgetOf(payroll, month);
        if (existing.isEmpty() && coveredByLongerBudget(payroll, month)) return;

        Budget budget = existing.orElseGet(() -> {
            Budget created = new Budget();
            created.setCategory(payroll);
            created.setPeriodStart(month.atDay(1));
            created.setPeriodEnd(month.atEndOfMonth());
            created.setActive(true);
            return created;
        });
        budget.setLimitAmount(amount);
        // Un sou és un import, no un percentatge de res.
        budget.setPercentage(null);
        budgetRepository.save(budget);
    }

    /** El pressupost d'una categoria que és exactament d'aquest mes. */
    private Optional<Budget> monthlyBudgetOf(Category category, YearMonth month) {
        return activeBudgetsOverlapping(month.atDay(1), month.atEndOfMonth()).stream()
                .filter(budget -> budget.getCategory().getId().equals(category.getId()))
                .filter(budget -> budget.getPeriodStart().equals(month.atDay(1))
                        && budget.getPeriodEnd().equals(month.atEndOfMonth()))
                .findFirst();
    }

    private boolean coveredByLongerBudget(Category category, YearMonth month) {
        return activeBudgetsOverlapping(month.atDay(1), month.atEndOfMonth()).stream()
                .anyMatch(budget -> budget.getCategory().getId().equals(category.getId()));
    }

    /**
     * Gasto acumulat del pressupost dins del seu període.
     *
     * Si el pressupost apunta a un grup, se sumen totes les fulles que en
     * pengen: el límit d'un grup és el sostre del conjunt. Si apunta a una
     * fulla, es comporta com abans, perquè leavesOf() d'una fulla retorna la
     * mateixa fulla.
     */
    private BigDecimal calculateCurrentSpent(Budget budget) {
        if (budget.getCategory() == null) return BigDecimal.ZERO;

        CategoryHierarchyService.Tree tree = hierarchyService.loadTree();
        Set<Long> leafIds = tree.leafIdsOf(budget.getCategory().getId());
        // Per línies i no per moviments, i amb el mateix criteri que la resta
        // de l'aplicació (MoneyFlows): d'un moviment dividit, cada part compta
        // a la seva categoria i només pel seu import.
        return new MoneyFlows(tree).sum(transactionLines.all(), leafIds, MoneyFlows.Kind.EXPENSE,
                budget.getPeriodStart(), budget.getPeriodEnd());
    }

    // ============ RESUM MENSUAL: COST DE VIDA I CAIXA ============
    //
    // Són dues preguntes diferents sobre el mateix mes:
    //
    //   COST DE VIDA  "quant em costa viure?"  Els fixos hi entren
    //                 prorratejats, tant si el càrrec cau aquest mes com si
    //                 no. Una assegurança de 600 € l'any hi suma 50 € cada
    //                 mes, sempre.
    //
    //   CAIXA         "quants diners han sortit del compte?"  Els moviments
    //                 reals del mes, tal com han passat. El mes que es cobra
    //                 l'assegurança, hi surten els 600 € de cop.
    //
    // La primera serveix per planificar; la segona, per quadrar el compte.

    // ============ EL REPARTIMENT ÉS EN CASCADA ============
    //
    // El sou es reparteix per nivells, i cada nivell es reparteix dins del que
    // li ha tocat al de sobre:
    //
    //   sou  ──> FIXOS      import exacte de cada bloc
    //        └─> VARIABLES  el que queda: sou − fixos
    //            I ESTALVI  └─> blocs        % d'aquest bot, el mateix per als dos
    //                                        └─> subseccions  % del bloc
    //
    // Per això un percentatge **no** és sempre del sou: és del bot del nivell
    // de sobre. Dir "30% de despeses variables" i "30% del sou" són coses
    // diferents, i abans no es podien distingir.
    //
    // La base de cada node és, en aquest ordre: el que té assignat el seu pare
    // si el pare té una assignació pròpia; si no, la base del pare. Sense
    // aquesta segona regla hi hauria una pescadilla: el bot d'un grup sense
    // assignació surt de sumar els fills, i els fills no poden agafar un
    // percentatge d'una xifra que encara no existeix.

    private static final String SECTION_FIXED = "FIXED";
    private static final String SECTION_VARIABLE = "VARIABLE";
    /**
     * Els ingressos no són una tercera manera de gastar: són d'on surten els
     * diners. Van en una secció a part perquè, barrejats amb els blocs de
     * despesa, semblaven un bloc variable amb zero euros assignats i el que
     * mesuraven no tenia res a veure amb el que mesuraven els seus veïns.
     */
    private static final String SECTION_INCOME = "INCOME";
    /**
     * Estalvi i inversió: el que s'aparta, no el que es gasta.
     *
     * Es reparteix del mateix bot que els variables, a posta: del que sobra dels
     * fixos l'usuari en reparteix percentatges, i l'estalvi n'és un. Una
     * secció que es repartís abans dels variables (la de la migració 014)
     * deixava el seu percentatge fora d'aquest bot, i es va treure.
     *
     * El que la fa una secció és com es mesura: el real no és el que s'ha
     * gastat sinó el que ha passat a un compte d'estalvi o d'inversió
     * (estalviat). El que es paga després amb aquests diners —un regal amb el
     * que s'havia apartat— és despesa, i surt a part com a "gastat del fons".
     */
    private static final String SECTION_SAVINGS = "SAVINGS";

    /** Les freqüències que no es cobren cada mes. */
    private static final Set<String> UNEVEN_FREQUENCIES = Set.of("TRIMESTRAL", "ANUAL");

    /** El sentit d'un recurrent, al seu camp tipus. */
    private static final String EXPENSE = "EXPENSE";
    private static final String INCOME = "INCOME";

    /**
     * Resum del mes: capçalera amb el sou de referència i l'arbre de grups.
     *
     * Retorna un objecte i no una llista perquè el repartiment per
     * percentatges necessita dir sobre quin sou s'ha calculat: una llista de
     * grups amb sostres, sense la base, no es pot interpretar.
     */
    public Map<String, Object> getMonthlySummary(int year, int month) {
        YearMonth period = YearMonth.of(year, month);
        LocalDate from = period.atDay(1);
        LocalDate to = period.atEndOfMonth();

        IncomeBaseService.Base base = incomeBaseService.resolve(period);
        BigDecimal salary = base.isDefined() ? base.amount() : null;

        CategoryHierarchyService.Tree tree = hierarchyService.loadTree();
        Map<Long, BigDecimal> amountsByCategory = monthlyAmounts(from, to);
        Map<Long, BigDecimal> percentagesByCategory = monthlyPercentages(from, to);
        Map<Long, List<RecurringTransaction>> recurringByCategory = activeRecurringByCategory(from, to);
        Map<Long, BigDecimal> debtInstallmentsByCategory = debtService.installmentsDueByCategory(from, to);
        // Un sol cop per a tot el resum: cada fulla en filtra les seves.
        List<Line> lines = transactionLines.all();

        // Què és cada línia (ingrés, despesa, estalvi o res) ho decideix
        // MoneyFlows, el mateix que fan servir l'anàlisi i el tauler.
        MoneyFlows flows = new MoneyFlows(tree);
        Context context = new Context(tree, flows, amountsByCategory, percentagesByCategory,
                recurringByCategory, debtInstallmentsByCategory, lines, from, to, salary);

        BigDecimal realIncome = flows.sum(lines, MoneyFlows.Kind.INCOME, from, to);
        // El que hi ha per repartir surt de la secció d'ingressos: la nòmina hi
        // és un bloc més, al costat dels regals i de qualsevol altra entrada.
        Income income = incomeAvailable(tree, flows, amountsByCategory, recurringByCategory, lines, from, to);
        // Amb la secció d'ingressos buida no hi hauria res a repartir i la
        // pantalla es quedaria morta, així que s'hi aplica el sou de referència.
        boolean fromIncomeSection = income.total().signum() > 0;
        BigDecimal available = fromIncomeSection ? income.total() : salary;

        // Els fixos es reparteixen primer perquè el bot dels variables és
        // justament el que en queda. Es mesuren contra tot el disponible: són
        // la primera mossegada, no hi ha cap bot per sobre seu.
        //
        // L'estalvi es reparteix del mateix bot que els variables (vegeu
        // SECTION_SAVINGS): del que sobra dels fixos es reparteixen
        // percentatges, i l'estalvi n'és un.
        List<Map<String, Object>> fixedNodes = new ArrayList<>();
        List<Map<String, Object>> incomeNodes = new ArrayList<>();
        List<Category> variableRoots = new ArrayList<>();
        List<Category> savingsRoots = new ArrayList<>();
        for (Category root : tree.roots()) {
            switch (tree.sectionOfRoot(root)) {
                case SECTION_FIXED -> fixedNodes.add(context.buildNode(root, available, SECTION_FIXED));
                // Els ingressos no es reparteixen: no tenen bot del qual penjar.
                case SECTION_INCOME -> incomeNodes.add(context.buildNode(root, null, SECTION_INCOME));
                case SECTION_SAVINGS -> savingsRoots.add(root);
                default -> variableRoots.add(root);
            }
        }

        BigDecimal fixedTotal = sumPlans(fixedNodes);
        // Si no hi ha sou definit no hi ha bot de variables, i els percentatges
        // no donen cap xifra: val més no ensenyar-ne cap que ensenyar-ne una
        // d'inventada.
        BigDecimal variablePot = remainder(available, fixedTotal);

        List<Map<String, Object>> variableNodes = new ArrayList<>();
        for (Category root : variableRoots) {
            variableNodes.add(context.buildNode(root, variablePot, SECTION_VARIABLE));
        }
        List<Map<String, Object>> savingsNodes = new ArrayList<>();
        for (Category root : savingsRoots) {
            savingsNodes.add(context.buildNode(root, variablePot, SECTION_SAVINGS));
        }
        BigDecimal variableTotal = sumPlans(variableNodes);
        BigDecimal savingsTotal = sumPlans(savingsNodes);
        BigDecimal assignedTotal = fixedTotal.add(variableTotal).add(savingsTotal);
        // El que queda per repartir del bot compartit: el mateix per a les dues
        // seccions, perquè un euro que va a estalvi ja no pot anar a variables.
        BigDecimal sharedLeft = variablePot == null ? null : variablePot.subtract(variableTotal).subtract(savingsTotal);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("periode", period.toString());
        summary.put("sou_base", base.amount());
        summary.put("sou_base_origen", base.origin().name());
        summary.put("ingressos_reals", realIncome);
        summary.put("ingressos_previstos", income.forecast());
        // El que hi ha de debò per repartir aquest mes: la suma dels ingressos.
        summary.put("total_disponible", available);
        summary.put("total_disponible_origen", fromIncomeSection ? "INGRESSOS" : "SOU");
        summary.put("total_assignat", assignedTotal);
        summary.put("percentatge_assignat", shareOf(assignedTotal, available));
        // Els ingressos van primer: és d'on surt tot el que reparteixen les
        // altres seccions, i llegit de dalt a baix explica el mes sencer.
        summary.put("seccions", List.of(
                // No reparteixen res, així que no tenen bot ni percentatge.
                section(SECTION_INCOME, null, sumPlans(incomeNodes), null, incomeNodes),
                section(SECTION_FIXED, available, fixedTotal, available, fixedNodes),
                section(SECTION_VARIABLE, variablePot, variableTotal, available, variableNodes, sharedLeft),
                section(SECTION_SAVINGS, variablePot, savingsTotal, available, savingsNodes, sharedLeft)));
        // L'arbre pla de primer nivell es manté: hi ha consultes que només
        // volen els grups i no els importa a quina secció cauen.
        List<Map<String, Object>> allRoots = new ArrayList<>(fixedNodes);
        allRoots.addAll(variableNodes);
        allRoots.addAll(savingsNodes);
        allRoots.addAll(incomeNodes);
        summary.put("grups", allRoots);
        return summary;
    }

    private Map<String, Object> section(String type, BigDecimal pot, BigDecimal assigned,
                                        BigDecimal available, List<Map<String, Object>> nodes) {
        return section(type, pot, assigned, available, nodes, pot == null ? null : pot.subtract(assigned));
    }

    /**
     * @param left el que queda per repartir del bot. Als variables i a
     *             l'estalvi és el mateix, perquè comparteixen el bot.
     */
    private Map<String, Object> section(String type, BigDecimal pot, BigDecimal assigned,
                                        BigDecimal available, List<Map<String, Object>> nodes, BigDecimal left) {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("tipus", type);
        // El bot dels fixos és tot el disponible; el dels variables, el que en
        // queda. Els ingressos no en tenen: no reparteixen res.
        section.put("base", pot);
        section.put("assignat", assigned);
        // Als ingressos, el "real" és el que ha entrat de debò; a la resta, el
        // que ha costat viure. Serveix per comparar el pla amb el que ha passat
        // sense haver de sumar els nodes a mà.
        section.put("real", nodes.stream()
                .map(node -> (BigDecimal) node.get("cost_vida_real"))
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        section.put("percentatge_del_sou", shareOf(assigned, available));
        section.put("restant", left);
        if (SECTION_SAVINGS.equals(type)) {
            section.put("gastat_del_fons", nodes.stream()
                    .map(node -> (BigDecimal) node.get("gastat_del_fons"))
                    .filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        section.put("grups", nodes);
        return section;
    }

    /** El que queda d'un bot després dels fixos. Null si no hi ha bot. */
    private static BigDecimal remainder(BigDecimal pot, BigDecimal assigned) {
        return pot == null ? null : pot.subtract(assigned).max(BigDecimal.ZERO);
    }

    private BigDecimal sumPlans(List<Map<String, Object>> nodes) {
        return nodes.stream()
                .map(node -> (BigDecimal) node.get("cost_vida_pla"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Quin tant per cent d'una base representa un import. Null si no hi ha base. */
    private BigDecimal shareOf(BigDecimal amount, BigDecimal base) {
        if (amount == null || base == null || base.signum() == 0) return null;
        return amount.multiply(BigDecimal.valueOf(100))
                .divide(base, 2, RoundingMode.HALF_UP);
    }

    /** @param total el que hi ha per repartir; forecast, la part que era previsible. */
    private record Income(BigDecimal total, BigDecimal forecast) {}

    /**
     * El que hi ha per repartir aquest mes: la suma de la secció d'ingressos.
     *
     * La nòmina no és la base del pressupost, és un bloc d'ingrés més. Al
     * costat hi poden anar un regal, un premi o una feina puntual, i tots
     * eixamplen el que es pot repartir exactament igual.
     *
     * Cada fulla aporta **el que sigui més gran entre la previsió i el que ha
     * entrat de debò**:
     *
     *   PREVIST 3.300, REBUT 0      aporta 3.300. La nòmina encara no s'ha
     *                               importat, però se sap que arribarà: sense
     *                               això, un mes sense extracte no tindria res
     *                               a repartir.
     *   PREVIST 3.300, REBUT 3.400  aporta 3.400. El que ha passat mana sobre
     *                               el que es comptava.
     *   PREVIST 0,     REBUT 500    aporta 500. Un regal no estava previst.
     *
     * Prendre el màxim i no la suma és el que impedeix comptar dues vegades la
     * mateixa nòmina: la previsió i el moviment real són la mateixa cosa vista
     * dos cops, no dos ingressos.
     *
     * La previsió és la que s'ha posat al mes o, si no n'hi ha, la dels seus
     * ingressos recurrents: és el mateix criteri que a buildNode.
     */
    private Income incomeAvailable(CategoryHierarchyService.Tree tree,
                                   MoneyFlows flows,
                                   Map<Long, BigDecimal> forecasts,
                                   Map<Long, List<RecurringTransaction>> recurring,
                                   List<Line> lines,
                                   LocalDate from, LocalDate to) {
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal forecastTotal = BigDecimal.ZERO;

        for (Category root : tree.roots()) {
            if (!SECTION_INCOME.equals(tree.sectionOfRoot(root))) continue;

            for (Category leaf : tree.leavesOf(root.getId())) {
                BigDecimal received = flows.sum(lines, Set.of(leaf.getId()), MoneyFlows.Kind.INCOME, from, to);
                BigDecimal assigned = forecasts.get(leaf.getId());
                BigDecimal forecast = assigned != null ? assigned : proratedFor(leaf, recurring, INCOME);
                total = total.add(received.max(forecast));
                forecastTotal = forecastTotal.add(forecast);
            }
        }
        return new Income(total, forecastTotal);
    }

    /** Percentatges vigents durant el mes, indexats per categoria. */
    private Map<Long, BigDecimal> monthlyPercentages(LocalDate from, LocalDate to) {
        Map<Long, BigDecimal> percentages = new HashMap<>();
        for (Budget budget : activeBudgetsOverlapping(from, to)) {
            if (budget.getPercentage() == null) continue;
            percentages.merge(budget.getCategory().getId(), budget.getPercentage(), BigDecimal::add);
        }
        return percentages;
    }

    /**
     * Tot el que un recorregut de l'arbre necessita i no canvia entre nodes.
     *
     * Va en un objecte perquè buildNode ja arrossegava set paràmetres i l'únic
     * que varia de debò a cada crida és el node i la seva base.
     */
    private final class Context {
        private final CategoryHierarchyService.Tree tree;
        private final MoneyFlows flows;
        private final Map<Long, BigDecimal> amounts;
        private final Map<Long, BigDecimal> percentages;
        private final Map<Long, List<RecurringTransaction>> recurring;
        private final Map<Long, BigDecimal> debtInstallments;
        private final List<Line> lines;
        private final LocalDate from;
        private final LocalDate to;
        private final BigDecimal salary;

        private Context(CategoryHierarchyService.Tree tree,
                        MoneyFlows flows,
                        Map<Long, BigDecimal> amounts,
                        Map<Long, BigDecimal> percentages,
                        Map<Long, List<RecurringTransaction>> recurring,
                        Map<Long, BigDecimal> debtInstallments,
                        List<Line> lines,
                        LocalDate from, LocalDate to, BigDecimal salary) {
            this.tree = tree;
            this.flows = flows;
            this.amounts = amounts;
            this.percentages = percentages;
            this.recurring = recurring;
            this.debtInstallments = debtInstallments;
            this.lines = lines;
            this.from = from;
            this.to = to;
            this.salary = salary;
        }

        /**
         * @param base    bot del nivell de sobre, sobre el qual es mesuren els
         *                percentatges d'aquest node. Null si no es pot saber
         *                perquè no hi ha sou definit.
         * @param section secció on viu el bloc del qual penja aquest node. Cal
         *                arrossegar-la fins a les fulles perquè decideix què es
         *                mesura: als ingressos, els moviments d'entrada; a la
         *                resta, els de despesa.
         */
        private Map<String, Object> buildNode(Category category, BigDecimal base, String section) {
            Long id = category.getId();

            // Un percentatge mana sobre l'import: el bot es recalcula cada mes
            // a partir de la base, així que si el sou canvia, s'hi ajusta sol.
            // Sense base, un percentatge no dona cap xifra i el node es queda
            // sense assignació pròpia, en comptes de caure a l'import antic.
            BigDecimal declaredPercent = percentages.get(id);
            BigDecimal assigned = declaredPercent != null
                    ? applyPercent(base, declaredPercent)
                    : amounts.get(id);

            Map<String, Object> node = new LinkedHashMap<>();
            node.put("categoria", category);
            node.put("es_grup", tree.isGroup(id));
            node.put("quantitat_limit", amounts.get(id));
            node.put("percentatge", declaredPercent);
            node.put("base_assignacio", base);

            List<Category> children = tree.childrenByParent().getOrDefault(id, List.of());

            // Els fills es reparteixen el que li ha tocat al pare. Si el pare
            // no té assignació pròpia, hereten la seva base: el seu bot sortirà
            // de sumar-los, i no poden ser alhora causa i conseqüència.
            BigDecimal childBase = assigned != null ? assigned : base;
            List<Map<String, Object>> subNodes = new ArrayList<>();
            for (Category child : children) {
                subNodes.add(buildNode(child, childBase, section));
            }

            BigDecimal plan = children.isEmpty()
                    ? fillLeaf(node, category, assigned, section)
                    : fillGroup(node, subNodes, assigned);

            // Un fix anual o trimestral no es cobra cada mes: el mes que cau,
            // el real passa de llarg del pla sense que res vagi malament.
            node.put("carrec_irregular", children.isEmpty()
                    ? chargedUnevenly(category, SECTION_INCOME.equals(section) ? INCOME : EXPENSE)
                    : subNodes.stream().anyMatch(sub -> Boolean.TRUE.equals(sub.get("carrec_irregular"))));
            node.put("percentatge_efectiu", shareOf(plan, base));
            node.put("percentatge_del_sou", shareOf(plan, salary));
            // El que un grup té assignat i encara no ha repartit entre els seus
            // fills. Només té sentit si el bot el marca ell: si surt de sumar
            // els fills, per definició no en sobra res.
            node.put("restant", assigned != null && !children.isEmpty()
                    ? assigned.subtract(sumPlans(subNodes))
                    : null);
            node.put("subcategories", subNodes);
            return node;
        }

        /**
         * Si algun recurrent de la fulla es cobra cada tres mesos o cada any:
         * el pla en reparteix el prorrateig cada mes, però els diners surten
         * (o entren, una paga extra) de cop.
         */
        private boolean chargedUnevenly(Category leaf, String type) {
            return recurring.getOrDefault(leaf.getId(), List.of()).stream()
                    .filter(recurringTransaction -> type.equals(recurringTransaction.getType()))
                    .map(RecurringTransaction::getFrequency)
                    .anyMatch(frequency -> frequency != null
                            && UNEVEN_FREQUENCIES.contains(frequency.toUpperCase()));
        }

        /** Fulla: aquí és on es mesura de debò. Retorna el pla. */
        private BigDecimal fillLeaf(Map<String, Object> node, Category category,
                                    BigDecimal assigned, String section) {

            // Una categoria d'ingrés no gasta res: el que s'hi ha de veure és
            // el que hi ha entrat. Sense això, la nòmina sortia sempre a zero
            // perquè només es miraven els moviments de despesa.
            if (SECTION_INCOME.equals(section)) {
                BigDecimal received = flows.sum(lines, Set.of(category.getId()), MoneyFlows.Kind.INCOME, from, to);
                node.put("caixa_real", received);
                node.put("prorrateig_mensual", null);
                node.put("cost_vida_real", received);
                node.put("carrec_puntual_aquest_mes", false);

                // Aquí el "pla" és el que s'esperava cobrar: el que s'hagi dit
                // per a aquest mes o, si no, el que diuen els seus ingressos
                // recurrents. Abans una nòmina recurrent no hi comptava.
                BigDecimal expected = assigned != null ? assigned : proratedFor(category, recurring, INCOME);
                node.put("cost_vida_pla", expected);
                // El que aquesta categoria posa al total a repartir: el que ha
                // entrat o el que s'esperava, el que sigui més gran.
                node.put("aporta_al_disponible", received.max(expected));
                return expected;
            }

            if (SECTION_SAVINGS.equals(section)) {
                return fillSavingsLeaf(node, category, assigned);
            }

            // El que s'hi ha gastat, amb el criteri de MoneyFlows: el que torna
            // d'un compte d'estalvi a aquesta categoria en resta.
            BigDecimal real = flows.sum(lines, Set.of(category.getId()), MoneyFlows.Kind.EXPENSE, from, to);
            BigDecimal prorated = proratedFor(category, recurring, EXPENSE);
            // Les quotes pactades dels deutes que dec: diners que aquest mes ja
            // estan compromesos. Van a part del prorrateig perquè no són cap
            // cost fix: no es prorrategen ni tenen versions, s'acaben quan el
            // deute queda saldat.
            BigDecimal installments = debtInstallments.getOrDefault(category.getId(), BigDecimal.ZERO);
            boolean fixed = category.isFixed();

            node.put("caixa_real", real);
            node.put("prorrateig_mensual", prorated);
            node.put("quotes_deutes", installments);
            // Un fix compta pel que té compromès; un variable, pel que s'ha gastat.
            node.put("cost_vida_real", fixed ? prorated.add(installments) : real);
            // Serveix per entendre els pics de caixa: un fix anual que cau
            // aquest mes dispara la caixa sense que el cost de vida canviï.
            node.put("carrec_puntual_aquest_mes", fixed && real.signum() > 0);

            // El que l'usuari hagi assignat mana. Si no ha assignat res, la
            // fulla val el que diuen els seus recurrents: en una fixa és també
            // el que costa, i en una variable, el sostre amb què es compara el
            // que s'hi gasti. Abans una variable es quedava sense pla, i un
            // recurrent de la llum no sortia enlloc. Les quotes de deutes s'hi
            // sumen en tots dos casos: un compromís no deixa de ser-ho perquè
            // la fulla sigui variable.
            BigDecimal plan = assigned != null ? assigned : prorated.add(installments);
            node.put("cost_vida_pla", plan);
            return plan;
        }

        /**
         * Fulla d'estalvi: el real és el que s'ha apartat, no el que s'ha gastat.
         *
         * Amb el criteri de MoneyFlows, el mateix de l'anàlisi i el tauler:
         *
         * ESTALVIAT        el que hi ha anat, estigui marcat com a traspàs o
         *                  no, menys el que n'ha tornat. És el que es compara
         *                  amb el pla.
         * GASTAT DEL FONS  el que s'ha pagat amb aquesta categoria des d'un
         *                  compte d'estalvi: el regal comprat amb la targeta de
         *                  Trade Republic. És despesa, però del fons i no del
         *                  mes: no es resta de l'estalviat.
         */
        private BigDecimal fillSavingsLeaf(Map<String, Object> node, Category category, BigDecimal assigned) {
            Set<Long> ids = Set.of(category.getId());
            BigDecimal saved = flows.sum(lines, ids, MoneyFlows.Kind.SAVING, from, to);
            BigDecimal spentFromFund = flows.sum(lines, ids, MoneyFlows.Kind.EXPENSE, from, to);
            BigDecimal prorated = proratedFor(category, recurring, EXPENSE);

            node.put("caixa_real", saved);
            node.put("estalviat", saved);
            node.put("gastat_del_fons", spentFromFund);
            node.put("prorrateig_mensual", prorated);
            node.put("cost_vida_real", saved);
            node.put("carrec_puntual_aquest_mes", false);

            // Com a qualsevol fulla: mana el que s'hagi assignat, i si no, el
            // recurrent (un traspàs mensual a Trade Republic).
            BigDecimal plan = assigned != null ? assigned : prorated;
            node.put("cost_vida_pla", plan);
            return plan;
        }

        /** Grup: agrega els fills. No mesura res pel seu compte. Retorna el pla. */
        private BigDecimal fillGroup(Map<String, Object> node, List<Map<String, Object>> subNodes,
                                     BigDecimal assigned) {
            BigDecimal caixa = BigDecimal.ZERO;
            BigDecimal costReal = BigDecimal.ZERO;
            boolean anyOneOff = false;

            for (Map<String, Object> sub : subNodes) {
                caixa = caixa.add((BigDecimal) sub.get("caixa_real"));
                costReal = costReal.add((BigDecimal) sub.get("cost_vida_real"));
                anyOneOff |= Boolean.TRUE.equals(sub.get("carrec_puntual_aquest_mes"));
            }

            node.put("caixa_real", caixa);
            node.put("cost_vida_real", costReal);
            node.put("prorrateig_mensual", null);
            node.put("carrec_puntual_aquest_mes", anyOneOff);
            // Un grup d'estalvi (Inversió) també suma el que s'ha apartat i el
            // que s'ha gastat del fons.
            if (subNodes.stream().anyMatch(sub -> sub.containsKey("estalviat"))) {
                node.put("estalviat", sumOf(subNodes, "estalviat"));
                node.put("gastat_del_fons", sumOf(subNodes, "gastat_del_fons"));
            }

            // Una assignació posada directament al grup mana sobre la suma dels
            // fills: és el sostre que ha decidit l'usuari per al conjunt.
            BigDecimal plan = assigned != null ? assigned : sumPlans(subNodes);
            node.put("cost_vida_pla", plan);
            return plan;
        }

        private BigDecimal sumOf(List<Map<String, Object>> nodes, String key) {
            return nodes.stream()
                    .map(node -> (BigDecimal) node.get(key))
                    .filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        private BigDecimal applyPercent(BigDecimal base, BigDecimal percent) {
            if (base == null) return null;
            return base.multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        }
    }

    /**
     * Prorrateig mensual dels recurrents d'una fulla, d'un sol sentit.
     *
     * @param type EXPENSE a les fulles de despesa, INCOME a les d'ingressos:
     *             un recurrent de l'altre sentit no hi compta.
     */
    private BigDecimal proratedFor(Category leaf, Map<Long, List<RecurringTransaction>> recurring, String type) {
        return recurring.getOrDefault(leaf.getId(), List.of()).stream()
                .filter(recurringTransaction -> type.equals(recurringTransaction.getType()))
                .map(RecurringTransaction::getMonthlyAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * Recurrents que compten en algun dia del mes.
     *
     * Filtrar per vigència és el que fa que canviar un cost fix no reescrigui
     * els mesos passats: la versió vella segueix comptant fins al seu tancament.
     */
    private Map<Long, List<RecurringTransaction>> activeRecurringByCategory(LocalDate from, LocalDate to) {
        Map<Long, List<RecurringTransaction>> byCategory = new HashMap<>();
        for (RecurringTransaction recurring : recurringTransactionRepository.findByActiveTrue()) {
            if (recurring.getCategory() == null) continue;
            if (!recurring.isValidDuring(from, to)) continue;
            byCategory.computeIfAbsent(recurring.getCategory().getId(), missingCategoryId -> new ArrayList<>()).add(recurring);
        }
        return byCategory;
    }

    /**
     * Imports exactos vigents durant el mes, indexats per categoria.
     *
     * Els pressupostos per percentatge no hi surten: el seu import depèn del
     * bot del nivell de sobre, que encara no es coneix quan es llegeix la
     * taula. Es resolen al recorregut de l'arbre, on ja hi ha la base.
     */
    private Map<Long, BigDecimal> monthlyAmounts(LocalDate from, LocalDate to) {
        Map<Long, BigDecimal> amounts = new HashMap<>();
        for (Budget budget : activeBudgetsOverlapping(from, to)) {
            if (budget.getPercentage() != null || budget.getLimitAmount() == null) continue;
            amounts.merge(budget.getCategory().getId(), budget.getLimitAmount(), BigDecimal::add);
        }
        return amounts;
    }

    /**
     * Pressupostos actius que toquen el mes.
     *
     * Es considera vigent qualsevol pressupost el període del qual encavalqui
     * el mes, no només els que hi coincideixin exactament: així un pressupost
     * trimestral o anual també hi surt.
     */
    private List<Budget> activeBudgetsOverlapping(LocalDate from, LocalDate to) {
        List<Budget> current = new ArrayList<>();
        for (Budget budget : budgetRepository.findByActiveTrue()) {
            if (budget.getCategory() == null) continue;
            if (budget.getPeriodStart() == null || budget.getPeriodEnd() == null) continue;
            if (budget.getPeriodStart().isAfter(to) || budget.getPeriodEnd().isBefore(from)) continue;
            current.add(budget);
        }
        return current;
    }

    public BigDecimal getBudgetUsagePercentage(Budget budget) {
        BigDecimal limit = budget.getLimitAmount();
        if (limit == null || limit.signum() == 0) return BigDecimal.ZERO;

        return calculateCurrentSpent(budget)
                .multiply(BigDecimal.valueOf(100))
                .divide(limit, 2, RoundingMode.HALF_UP);
    }
}
