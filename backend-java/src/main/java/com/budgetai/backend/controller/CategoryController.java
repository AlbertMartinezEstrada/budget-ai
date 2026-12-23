package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.model.Category;
import com.budgetai.backend.service.CategoryService;
import com.budgetai.backend.service.NotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Gestió de categories. El llistat vivia a TransactionController; s'ha
 * mogut aquí en afegir-hi escriptura, mantenint la mateixa ruta perquè el
 * frontend no se n'assabenti.
 */
@RestController
@RequestMapping("/categories")
public class CategoryController {

    private final CategoryService categoryService;

    public CategoryController(CategoryService categoryService) {
        this.categoryService = categoryService;
    }

    @GetMapping
    public List<Category> getAll() {
        return categoryService.getAll();
    }

    @GetMapping("/{id}")
    public ResponseEntity<Category> getById(@PathVariable Long id) {
        return categoryService.getById(id)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> new NotFoundException("not-found.category", id));
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody Category category,
                                    @RequestParam(name = "moure_moviments", defaultValue = "false") boolean moveTransactions) {
        try {
            return ResponseEntity.ok(categoryService.create(category, moveTransactions));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", Messages.forUser(exception)));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody Category category,
                                    @RequestParam(name = "moure_moviments", defaultValue = "false") boolean moveTransactions) {
        try {
            return ResponseEntity.ok(categoryService.update(id, category, moveTransactions));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", Messages.forUser(exception)));
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable Long id) {
        try {
            categoryService.delete(id);
            return ResponseEntity.ok(Map.of("message", Messages.get("categories.deleted")));
        } catch (IllegalStateException exception) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", Messages.forUser(exception)));
        }
    }
}
