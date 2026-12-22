package com.budgetai.backend.integration;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Company;
import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.repository.CategoryRepository;
import com.budgetai.backend.repository.CompanyRepository;
import com.budgetai.backend.repository.TransactionRepository;
import com.budgetai.backend.service.BankReaderService;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Els set moviments de test_bank_statement.csv, desats i classificats a mà: les
 * preguntes d'EvaluationTest han de tenir una sola resposta bona.
 */
@TestComponent
class SampleStatement {

    private record Classification(String company, String category) {}

    private static final Map<String, Classification> BY_CONCEPT = Map.of(
            "MERCADONA BARCELONA", new Classification("Mercadona", "Supermercat"),
            "REST. EL TRULL GIRONA", new Classification("Restaurant El Trull", "Restaurants"),
            "AMAZON*MARKETPLACE", new Classification("Amazon", "Compres"),
            "SHELL GASOLINERA", new Classification("Shell", "Gasolina"),
            "NETFLIX SUBSCRIPTION", new Classification("Netflix", "Subscripcions"),
            "BIZUM DE MARTA", new Classification("Marta", "Bizums rebuts"),
            "BIZUM DE JOAN", new Classification("Joan", "Bizums rebuts"));

    private final BankReaderService bankReader;
    private final TransactionRepository transactions;
    private final CategoryRepository categories;
    private final CompanyRepository companies;

    SampleStatement(BankReaderService bankReader, TransactionRepository transactions,
                    CategoryRepository categories, CompanyRepository companies) {
        this.bankReader = bankReader;
        this.transactions = transactions;
        this.categories = categories;
        this.companies = companies;
    }

    void load() throws IOException {
        List<Transaction> statement = bankReader.readBankCsv(new MockMultipartFile("file", "test_bank_statement.csv",
                "text/csv", Files.readAllBytes(Path.of("..", "test_bank_statement.csv"))));
        Map<String, Category> saved = new HashMap<>();
        for (Transaction transaction : statement) {
            Classification classification = BY_CONCEPT.get(transaction.getOriginalConcept());
            transaction.setCompany(companies.save(new Company(classification.company())));
            transaction.setCategory(saved.computeIfAbsent(classification.category(),
                    name -> categories.save(new Category(name))));
            transactions.save(transaction);
        }
    }
}
