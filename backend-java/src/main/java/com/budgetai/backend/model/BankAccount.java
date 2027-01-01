package com.budgetai.backend.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/** Un compte del banc, i el compte de l'aplicació on van els seus moviments. */
@Entity
@Table(name = "bank_accounts")
@Getter
@Setter
@NoArgsConstructor
public class BankAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    @JoinColumn(name = "connexio_id")
    private BankConnection connection;

    /** Amb què es demanen els moviments. Canvia cada vegada que es renova el permís. */
    @Column(name = "uid", nullable = false)
    private String uid;

    /** El mateix compte té sempre el mateix: és com es reconeix en renovar. */
    @Column(name = "identificador", nullable = false, unique = true)
    private String identifier;

    @Column(name = "nom")
    private String name;

    @Column(name = "iban_final", length = 4)
    private String ibanEnding;

    @Column(name = "moneda", length = 5)
    private String currency;

    /** Null: encara no s'ha dit a quin compte va, i no es consulta. */
    @ManyToOne
    @JoinColumn(name = "account_id")
    private Account account;

    @Column(name = "des_de")
    private LocalDate syncFrom;

    @Column(name = "darrer_intent")
    private Instant lastAttemptAt;

    @Column(name = "actualitzat")
    private Instant syncedAt;

    /** Per què ha fallat l'últim intent (BankServiceException.Reason), o null. */
    @Column(name = "error", length = 20)
    private String lastError;
}
