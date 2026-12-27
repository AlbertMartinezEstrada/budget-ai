package com.budgetai.backend.bank;

import com.budgetai.backend.model.Transaction;
import com.budgetai.backend.service.TransactionHasher;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

import static com.budgetai.backend.bank.EnableBankingClient.firstText;
import static com.budgetai.backend.bank.EnableBankingClient.text;

/**
 * Passa les línies d'Enable Banking a moviments, com BankReaderService amb un CSV.
 *
 * La identitat és el mateix hash dels extractes i no entry_reference: no tots
 * els bancs n'envien, i en confirmar una revisió el hash es torna a calcular
 * des del moviment.
 */
@Component
public class BankStatementReader {

    private final TransactionHasher hasher;

    public BankStatementReader(TransactionHasher hasher) {
        this.hasher = hasher;
    }

    public List<Transaction> read(List<JsonNode> bankLines, LocalDate from) {
        List<Transaction> transactions = new ArrayList<>();
        for (JsonNode bankLine : bankLines) {
            Transaction transaction = readLine(bankLine);
            if (transaction == null || transaction.getDate().isBefore(from)) continue;
            transaction.setVerificationHash(hasher.hash(transaction));
            transactions.add(transaction);
        }
        hasher.numberRepeatedLines(transactions);
        return transactions;
    }

    /** Null si no és un moviment fet: un de pendent encara pot canviar o desaparèixer. */
    private static Transaction readLine(JsonNode bankLine) {
        String status = text(bankLine, "status");
        if (status != null && !"BOOK".equals(status)) return null;

        String date = firstText(text(bankLine, "booking_date"), text(bankLine, "value_date"),
                text(bankLine, "transaction_date"));
        String signedAmount = text(bankLine.path("transaction_amount"), "amount");
        if (date == null || signedAmount == null) return null;

        BigDecimal amount = new BigDecimal(signedAmount).setScale(2, RoundingMode.HALF_UP);
        if (amount.signum() == 0) return null;

        // El sentit és a l'indicador. L'import hauria de ser sempre positiu, però
        // Trade Republic envia les sortides en negatiu i també amb DBIT.
        String indicator = text(bankLine, "credit_debit_indicator");
        boolean outgoing = indicator != null ? "DBIT".equals(indicator) : amount.signum() < 0;

        String otherParty = text(bankLine.path(outgoing ? "creditor" : "debtor"), "name");
        String currency = text(bankLine.path("transaction_amount"), "currency");

        Transaction transaction = new Transaction();
        transaction.setDate(LocalDate.parse(date.substring(0, 10)));
        transaction.setAmount(amount.abs());
        transaction.setType(outgoing ? "EXPENSE" : "INCOME");
        transaction.setOriginalConcept(firstText(remittanceText(bankLine), otherParty, text(bankLine, "note")));
        transaction.setCompanyName(firstText(otherParty));
        transaction.setCurrency(currency);
        transaction.setStatementCurrency(currency);
        return transaction;
    }

    private static String remittanceText(JsonNode bankLine) {
        StringJoiner lines = new StringJoiner(" ");
        for (JsonNode line : bankLine.path("remittance_information")) {
            if (!line.isNull()) lines.add(line.asString());
        }
        return lines.toString().replaceAll("\\s+", " ").strip();
    }
}
