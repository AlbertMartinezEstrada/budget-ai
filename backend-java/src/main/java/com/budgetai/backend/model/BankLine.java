package com.budgetai.backend.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Una línia que ha enviat el banc, i què se n'ha fet. */
@Entity
@Table(name = "bank_lines")
@Getter
@Setter
@NoArgsConstructor
public class BankLine {

    public enum Status { PENDING, SAVED, DISCARDED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false, fetch = FetchType.LAZY)
    @JoinColumn(name = "bank_account_id")
    private BankAccount bankAccount;

    @Column(name = "hash", nullable = false)
    private String hash;

    @Column(name = "data", nullable = false)
    private LocalDate date;

    @Column(name = "tipus", nullable = false, length = 20)
    private String type;

    @Column(name = "import", nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    @Column(name = "concepte")
    private String concept;

    @Column(name = "moneda", length = 5)
    private String currency;

    @Column(name = "repeticio")
    private Integer occurrence;

    @Column(name = "empresa")
    private String companyName;

    @Column(name = "categoria", length = 100)
    private String categoryName;

    @Column(name = "descripcio")
    private String shortDescription;

    @Column(name = "categoria_dubtosa")
    private Boolean doubtfulCategory;

    @Enumerated(EnumType.STRING)
    @Column(name = "estat", nullable = false, length = 20)
    private Status status;

    public static BankLine of(BankAccount bankAccount, Transaction transaction, Status status) {
        BankLine line = new BankLine();
        line.bankAccount = bankAccount;
        line.hash = transaction.getVerificationHash();
        line.date = transaction.getDate();
        line.type = transaction.getType();
        line.amount = transaction.getAmount();
        line.concept = transaction.getOriginalConcept();
        line.currency = transaction.getCurrency();
        line.occurrence = transaction.getFileOccurrence();
        line.companyName = shortened(transaction.getCompanyName(), 255);
        line.categoryName = shortened(transaction.getCategoryName(), 100);
        line.shortDescription = transaction.getShortDescription();
        line.doubtfulCategory = transaction.getDoubtfulCategory();
        line.status = status;
        return line;
    }

    /** El moviment que en sortiria, com si s'acabés de llegir d'un extracte. */
    public Transaction toTransaction() {
        Transaction transaction = new Transaction();
        transaction.setVerificationHash(hash);
        transaction.setDate(date);
        transaction.setType(type);
        transaction.setAmount(amount);
        transaction.setOriginalConcept(concept);
        transaction.setCurrency(currency);
        transaction.setStatementCurrency(currency);
        transaction.setFileOccurrence(occurrence);
        transaction.setCompanyName(companyName);
        transaction.setCategoryName(categoryName);
        transaction.setShortDescription(shortDescription);
        transaction.setDoubtfulCategory(doubtfulCategory);
        return transaction;
    }

    private static String shortened(String text, int maximum) {
        return text != null && text.length() > maximum ? text.substring(0, maximum) : text;
    }
}
