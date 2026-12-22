package com.budgetai.backend.controller;

import com.budgetai.backend.service.TransactionSearchService;
import com.budgetai.backend.service.TransactionSearchService.SimilarTransaction;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Buscar moviments pel que volen dir. */
@RestController
public class TransactionSearchController {

    private final TransactionSearchService search;

    public TransactionSearchController(TransactionSearchService search) {
        this.search = search;
    }

    @GetMapping("/gastos/cerca")
    public List<SimilarTransaction> search(@RequestParam(name = "text", defaultValue = "") String text) {
        return AiResponses.orError(AiResponses.Feature.SEARCH, () -> search.search(text));
    }
}
