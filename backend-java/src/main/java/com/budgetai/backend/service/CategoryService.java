package com.budgetai.backend.service;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.RecurringTransactionRepository;
import com.budgetai.backend.repository.TransactionPartRepository;
import com.budgetai.backend.repository.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final TransactionRepository transactionRepository;
    private final TransactionPartRepository transactionPartRepository;
    private final RecurringTransactionRepository recurringTransactionRepository;
    private final CategoryHierarchyService hierarchyService;

    public CategoryService(CategoryRepository categoryRepository,
                           TransactionRepository transactionRepository,
                           TransactionPartRepository transactionPartRepository,
                           RecurringTransactionRepository recurringTransactionRepository,
                           CategoryHierarchyService hierarchyService) {
        this.categoryRepository = categoryRepository;
        this.transactionRepository = transactionRepository;
        this.transactionPartRepository = transactionPartRepository;
        this.recurringTransactionRepository = recurringTransactionRepository;
        this.hierarchyService = hierarchyService;
    }

    public List<Category> getAll() {
        return categoryRepository.findAll();
    }

    public Optional<Category> getById(Long id) {
        return categoryRepository.findById(id);
    }

    @Transactional
    public Category create(Category category) {
        category.setName(requireFreeName(category.getName(), null));
        validateParent(category, null);
        return categoryRepository.save(category);
    }

    /** Actualització parcial: un camp absent no esborra el valor desat. */
    @Transactional
    public Category update(Long id, Category changes) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("not-found.category", id));

        if (changes.getName() != null) category.setName(requireFreeName(changes.getName(), id));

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

        return categoryRepository.save(category);
    }

    /**
     * El nom, sense espais als costats, si no el té ja una altra categoria.
     *
     * La base de dades també ho impedeix, però el seu error arribava a la
     * pantalla com a «Error intern» i no deia què calia canviar.
     */
    private String requireFreeName(String name, Long ownId) {
        if (name == null || name.isBlank()) throw new InvalidInputException("common.name-missing");
        String cleanName = name.strip();
        categoryRepository.findByName(cleanName)
                .filter(existing -> !existing.getId().equals(ownId))
                .ifPresent(existing -> {
                    throw new InvalidInputException("categories.name-taken", "name", cleanName);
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
        if (ownId != null && hierarchyService.loadTree().leafIdsOf(ownId).contains(parentId)) {
            throw new InvalidInputException("categories.group-inside-itself");
        }
    }

    @Transactional
    public void delete(Long id) {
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
        categoryRepository.deleteById(id);
    }
}
