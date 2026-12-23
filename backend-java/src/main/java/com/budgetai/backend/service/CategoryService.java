package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.DebtRepository;
import com.budgetai.backend.repository.ImportRuleRepository;
import com.budgetai.backend.repository.RecurringTransactionRepository;
import com.budgetai.backend.repository.TransactionPartRepository;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final TransactionRepository transactionRepository;
    private final TransactionPartRepository transactionPartRepository;
    private final RecurringTransactionRepository recurringTransactionRepository;
    private final ImportRuleRepository importRuleRepository;
    private final DebtRepository debtRepository;
    private final TransactionLines transactionLines;
    private final CategoryHierarchyService hierarchyService;

    public CategoryService(CategoryRepository categoryRepository,
                           TransactionRepository transactionRepository,
                           TransactionPartRepository transactionPartRepository,
                           RecurringTransactionRepository recurringTransactionRepository,
                           ImportRuleRepository importRuleRepository,
                           DebtRepository debtRepository,
                           TransactionLines transactionLines,
                           CategoryHierarchyService hierarchyService) {
        this.categoryRepository = categoryRepository;
        this.transactionRepository = transactionRepository;
        this.transactionPartRepository = transactionPartRepository;
        this.recurringTransactionRepository = recurringTransactionRepository;
        this.importRuleRepository = importRuleRepository;
        this.debtRepository = debtRepository;
        this.transactionLines = transactionLines;
        this.hierarchyService = hierarchyService;
    }

    public List<Category> getAll() {
        return categoryRepository.findAll();
    }

    public Optional<Category> getById(Long id) {
        return categoryRepository.findById(id);
    }

    /** @param moveTransactions si el grup triat ja tenia moviments, passar-los a aquesta */
    @Transactional
    public Category create(Category category, boolean moveTransactions) {
        category.setName(requireFreeName(category.getName(), null));
        validateParent(category, null);
        Category saved = categoryRepository.save(category);
        emptyNewGroup(saved, moveTransactions);
        return saved;
    }

    /** Actualització parcial: un camp absent no esborra el valor desat. */
    @Transactional
    public Category update(Long id, Category changes, boolean moveTransactions) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("not-found.category", id));

        boolean wasIncome = hierarchyService.loadTree().isIncome(id);

        // El formulari envia sempre el nom: si no canvia, no s'ha de tornar a
        // comprovar, o no es podria editar cap de dues que ja es diguin igual.
        if (changes.getName() != null && !changes.getName().equals(category.getName())) {
            String newName = requireFreeName(changes.getName(), id);
            if (!newName.equals(category.getName())) {
                requireNotUncategorized(category, "categories.uncategorized-rename");
                importRuleRepository.renameCategory(category.getName(), newName);
                category.setName(newName);
            }
        }

        // La naturalesa també es pot buidar: en un grup vol dir "torna a
        // deduir la secció de les subcategories". Com que un camp absent no
        // s'ha de tocar, cal un valor sentinella per distingir-ho, igual que
        // amb el pare.
        if (changes.getCostType() != null) {
            category.setCostType(Category.AUTO.equals(changes.getCostType())
                    ? null : changes.getCostType());
        }

        // El pare sí que es pot buidar explícitament, per treure una categoria
        // d'un grup: per això es distingeix "no enviat" de "enviat a null" amb
        // un valor sentinella negatiu.
        if (changes.getParentId() != null) {
            Long newParent = changes.getParentId() < 0 ? null : changes.getParentId();
            category.setParentId(newParent);
            validateParent(category, id);
        }

        Category saved = categoryRepository.save(category);
        requireContentsStillCount(saved, wasIncome);
        if (changes.getParentId() != null) emptyNewGroup(saved, moveTransactions);
        return saved;
    }

    /**
     * Una categoria no pot passar a ingressos, o sortir-ne, si el que té a dins deixaria de comptar.
     *
     * A ingressos el pressupost només hi mira el que entra, i a la resta de
     * seccions, el que surt: una despesa, una quota o un recurrent de l'altre
     * sentit desapareixien del pressupost sense que res ho digués. És la
     * mateixa regla que requireRecurringCategory, mirada des de la categoria.
     */
    private void requireContentsStillCount(Category category, boolean wasIncome) {
        CategoryHierarchyService.Tree tree = hierarchyService.loadTree();
        boolean income = tree.isIncome(category.getId());
        if (income == wasIncome) return;

        Set<Long> leafIds = tree.leavesOf(category.getId()).stream().map(Category::getId).collect(Collectors.toSet());
        if (!income) {
            long recurringIncome = recurringTransactionRepository.countCurrentByCategoriesAndType(leafIds, "INCOME");
            if (recurringIncome > 0) {
                throw new InvalidInputException("categories.leaves-income", "name", category.getName(), "count", recurringIncome);
            }
            return;
        }
        long expenses = transactionLines.all().stream()
                .filter(line -> "EXPENSE".equals(line.type()) && !line.excludedFromBudget())
                .filter(line -> line.category() != null && leafIds.contains(line.category().getId()))
                .count();
        long used = expenses + debtRepository.countByCategories(leafIds)
                + recurringTransactionRepository.countCurrentByCategoriesAndType(leafIds, "EXPENSE");
        if (used > 0) {
            throw new InvalidInputException("categories.enters-income", "name", category.getName(), "count", used);
        }
    }

    private static void requireNotUncategorized(Category category, String errorKey) {
        if (Category.UNCATEGORIZED.equals(category.getName())) {
            throw new InvalidInputException(errorKey, "name", category.getName());
        }
    }

    /**
     * Una categoria que passa a ser grup no pot quedar-se els seus moviments.
     *
     * El pressupost suma un grup per les seves subcategories, i el que ja s'havia
     * gastat a Transport desapareixia en crear-hi «Metro» a dins; l'anàlisi el
     * continuava comptant. Es pregunta, i si es diu que sí passen a la
     * subcategoria nova, amb els recurrents, les quotes de deutes i les regles.
     */
    private void emptyNewGroup(Category child, boolean moveTransactions) {
        if (child.getParentId() == null) return;
        Category group = categoryRepository.findById(child.getParentId()).orElseThrow();
        requireNotUncategorized(group, "categories.uncategorized-group");

        long used = transactionRepository.countByCategoryId(group.getId())
                + transactionPartRepository.countByCategory(group.getId())
                + recurringTransactionRepository.countByCategory(group.getId())
                + debtRepository.countByCategories(Set.of(group.getId()));
        if (used == 0) return;
        if (categoryRepository.existsByParentId(child.getId())) {
            throw new InvalidInputException("categories.group-in-use", "group", group.getName(), "count", used);
        }
        if (!moveTransactions) {
            throw new ConflictException("categories.group-move", "group", group.getName(), "name", child.getName(), "count", used);
        }
        transactionRepository.moveToCategory(group.getId(), child, child.getName());
        transactionPartRepository.moveToCategory(group.getId(), child);
        recurringTransactionRepository.moveToCategory(group.getId(), child);
        debtRepository.moveToCategory(group.getId(), child);
        importRuleRepository.renameCategory(group.getName(), child.getName());
    }

    /**
     * El nom, sense espais als costats, si no el té ja una altra categoria.
     *
     * La base de dades també ho impedeix, però el seu error arribava a la
     * pantalla com a «Error intern» i no deia què calia canviar.
     */
    private String requireFreeName(String name, Long ownId) {
        if (name == null || name.isBlank()) throw new InvalidInputException("common.name-missing");
        // Dos espais seguits no es veuen a la pantalla: semblarien dues iguals.
        String cleanName = name.strip().replaceAll("\\s+", " ");
        InputLimits.requireNameFits(cleanName, InputLimits.SHORT_NAME);
        categoryRepository.findAllByNameIgnoreCase(cleanName).stream()
                .filter(existing -> !existing.getId().equals(ownId))
                .findFirst()
                .ifPresent(existing -> {
                    throw new InvalidInputException("categories.name-taken", "name", existing.getName());
                });
        return cleanName;
    }

    /**
     * Impedeix cicles i pares inexistents.
     *
     * Sense això, posar-se un descendent com a pare deixaria una branca
     * desconnectada de l'arrel: no sortiria enlloc i el recorregut de l'arbre
     * podria no acabar mai.
     */
    private void validateParent(Category category, Long ownId) {
        Long parentId = category.getParentId();
        if (parentId == null) return;

        if (ownId != null && parentId.equals(ownId)) {
            throw new InvalidInputException("categories.own-group");
        }
        if (categoryRepository.findById(parentId).isEmpty()) {
            throw new InvalidInputException("categories.group-missing", "id", parentId);
        }
        if (ownId != null && hierarchyService.loadTree().isInside(parentId, ownId)) {
            throw new InvalidInputException("categories.group-inside-itself");
        }
    }

    @Transactional
    public void delete(Long id) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("not-found.category", id));
        if (Category.UNCATEGORIZED.equals(category.getName())) {
            throw new ConflictException("categories.uncategorized-delete", "name", category.getName());
        }
        // Les parts de moviments dividits també hi pengen: sense comptar-les,
        // esborrar la categoria fallaria per la clau forana amb un error intern.
        long used = transactionRepository.countByCategoryId(id) + transactionPartRepository.countByCategory(id);
        if (used > 0) {
            throw new ConflictException("categories.delete-has-transactions", "count", used);
        }
        if (!categoryRepository.findByParentId(id).isEmpty()) {
            throw new ConflictException("categories.delete-has-children");
        }
        // També les versions tancades d'un recurrent, que no surten a la llista
        // però expliquen els mesos passats.
        long recurring = recurringTransactionRepository.countByCategory(id);
        if (recurring > 0) {
            throw new ConflictException("categories.delete-has-recurring", "count", recurring);
        }
        // Un deute hi reserva la quota: la clau forana ho impedia amb un error intern.
        long debts = debtRepository.countByCategories(Set.of(id));
        if (debts > 0) {
            throw new ConflictException("categories.delete-has-debts", "count", debts);
        }
        // La regla continuaria posant una categoria que ja no existeix.
        long rules = importRuleRepository.countByCategoryName(category.getName());
        if (rules > 0) {
            throw new ConflictException("categories.delete-has-rules", "count", rules);
        }
        categoryRepository.deleteById(id);
    }
}
