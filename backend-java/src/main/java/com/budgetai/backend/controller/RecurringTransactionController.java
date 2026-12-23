package com.budgetai.backend.controller;

import com.budgetai.backend.i18n.Messages;
import com.budgetai.backend.model.RecurringTransaction;
import com.budgetai.backend.service.RecurringTransactionService;
import com.budgetai.backend.service.NotFoundException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/recurring")
public class RecurringTransactionController {

    @Autowired
    private RecurringTransactionService recurringTransactionService;

    @GetMapping
    public List<RecurringTransaction> getAllRecurringTransactions(
            @RequestParam(required = false, defaultValue = "false") boolean activeOnly) {
        if (activeOnly) {
            return recurringTransactionService.getActiveRecurringTransactions();
        }
        return recurringTransactionService.getAllRecurringTransactions();
    }

    @GetMapping("/{id}")
    public ResponseEntity<RecurringTransaction> getRecurringTransactionById(@PathVariable Long id) {
        return recurringTransactionService.getRecurringTransactionById(id)
                .map(ResponseEntity::ok)
                .orElseThrow(() -> new NotFoundException("not-found.recurring", id));
    }

    @PostMapping
    public ResponseEntity<RecurringTransaction> createRecurringTransaction(@RequestBody RecurringTransaction recurring) {
        RecurringTransaction created = recurringTransactionService.createRecurringTransaction(recurring);
        return ResponseEntity.ok(created);
    }

    @PutMapping("/{id}")
    public ResponseEntity<RecurringTransaction> updateRecurringTransaction(@PathVariable Long id,
                                                                             @RequestBody RecurringTransaction recurring) {
        // Sense try/catch: abans qualsevol error es tornava com un 404 buit.
        return ResponseEntity.ok(recurringTransactionService.updateRecurringTransaction(id, recurring));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> deleteRecurringTransaction(@PathVariable Long id) {
        recurringTransactionService.deleteRecurringTransaction(id);
        return ResponseEntity.ok(Map.of("message", Messages.get("recurring.deleted")));
    }

    @PostMapping("/process")
    public ResponseEntity<?> processDueRecurringTransactions() {
        try {
            RecurringTransactionService.ProcessResult result =
                    recurringTransactionService.processDueRecurringTransactions();
            return ResponseEntity.ok(Map.of(
                    "message", Messages.get("recurring.processed"),
                    "creats", result.created(),
                    "sense_compte", result.withoutAccount()));
        } catch (Exception exception) {
            return ResponseEntity.internalServerError().body(Map.of("error",
                    ClientErrors.messageFor(exception, "Processar recurrents")));
        }
    }
}
