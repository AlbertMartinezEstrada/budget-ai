package com.budgetai.backend.bank;

import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.service.TransactionHasher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Les línies tal com les envia cada banc. Tot són dades inventades. */
class BankStatementReaderTest {

    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);

    private final BankStatementReader reader = new BankStatementReader(new TransactionHasher());

    private List<Transaction> read(String json) {
        List<JsonNode> lines = new ArrayList<>();
        JsonMapper.builder().build().readTree(json).forEach(lines::add);
        return reader.read(lines, FROM);
    }

    @Test
    @DisplayName("Una despesa i un ingrés: el sentit surt de l'indicador i el concepte de remittance_information")
    void incomeAndExpense() {
        List<Transaction> transactions = read("""
                [{"status":"BOOK","booking_date":"2026-12-03","credit_debit_indicator":"DBIT",
                  "transaction_amount":{"currency":"EUR","amount":"12.5"},"creditor":{"name":"Forn Inventat"},
                  "remittance_information":["COMPRA  TARGETA","FORN"]},
                 {"status":"BOOK","booking_date":"2026-12-04","credit_debit_indicator":"CRDT",
                  "transaction_amount":{"currency":"EUR","amount":"900.00"},"debtor":{"name":"Empresa Inventada"},
                  "remittance_information":["NOMINA"]}]""");

        assertThat(transactions).hasSize(2);
        assertThat(transactions.get(0).getType()).isEqualTo("EXPENSE");
        assertThat(transactions.get(0).getAmount()).isEqualByComparingTo("12.50");
        assertThat(transactions.get(0).getOriginalConcept()).isEqualTo("COMPRA TARGETA FORN");
        assertThat(transactions.get(0).getCompanyName()).isEqualTo("Forn Inventat");
        assertThat(transactions.get(1).getType()).isEqualTo("INCOME");
        assertThat(transactions.get(1).getCompanyName()).isEqualTo("Empresa Inventada");
    }

    @Test
    @DisplayName("Trade Republic envia les sortides en negatiu i sense dir què són: import positiu i concepte buit")
    void tradeRepublic() {
        List<Transaction> transactions = read("""
                [{"status":"BOOK","booking_date":"2026-12-03","credit_debit_indicator":"DBIT",
                  "transaction_amount":{"currency":"EUR","amount":"-50.00"},"creditor":null,
                  "remittance_information":null}]""");

        assertThat(transactions).singleElement().satisfies(transaction -> {
            assertThat(transaction.getType()).isEqualTo("EXPENSE");
            assertThat(transaction.getAmount()).isEqualByComparingTo("50.00");
            assertThat(transaction.getOriginalConcept()).isNull();
        });
    }

    @Test
    @DisplayName("No es porta el que està pendent, el que no té data ni import, ni el d'abans del dia d'inici")
    void skipsWhatDidNotHappen() {
        assertThat(read("""
                [{"status":"PDNG","booking_date":"2026-12-03","credit_debit_indicator":"DBIT",
                  "transaction_amount":{"currency":"EUR","amount":"5"},"remittance_information":["PENDENT"]},
                 {"status":"BOOK","credit_debit_indicator":"DBIT",
                  "transaction_amount":{"currency":"EUR","amount":"5"},"remittance_information":["SENSE DATA"]},
                 {"status":"BOOK","booking_date":"2026-12-03","credit_debit_indicator":"DBIT",
                  "transaction_amount":{"currency":"EUR","amount":"0.00"},"remittance_information":["ZERO"]},
                 {"status":"BOOK","booking_date":"2026-11-30","credit_debit_indicator":"DBIT",
                  "transaction_amount":{"currency":"EUR","amount":"5"},"remittance_information":["ABANS"]}]"""))
                .isEmpty();
    }

    @Test
    @DisplayName("Dos viatges iguals el mateix dia són dos moviments")
    void identicalLinesAreDifferentTransactions() {
        String metro = """
                {"status":"BOOK","booking_date":"2026-12-03","credit_debit_indicator":"DBIT",
                 "transaction_amount":{"currency":"EUR","amount":"1.50"},"remittance_information":["METRO"]}""";
        List<Transaction> transactions = read("[" + metro + "," + metro + "]");

        assertThat(transactions).extracting(Transaction::getVerificationHash).doesNotHaveDuplicates().hasSize(2);
        assertThat(transactions.get(1).getFileOccurrence()).isEqualTo(2);
    }
}
