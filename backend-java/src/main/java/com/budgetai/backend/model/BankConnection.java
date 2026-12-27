package com.budgetai.backend.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * El permís que l'usuari ha donat a un banc per llegir-ne els moviments.
 *
 * Es crea abans d'anar a la web del banc, amb un valor (pendingState) que ha de
 * tornar amb el codi: així no s'accepta un codi que no hem demanat.
 */
@Entity
@Table(name = "bank_connections")
@Getter
@Setter
@NoArgsConstructor
public class BankConnection {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "banc", nullable = false)
    private String bankName;

    @Column(name = "pais", nullable = false, length = 2)
    private String country;

    @Column(name = "estat_pendent", length = 36)
    private String pendingState;

    @Column(name = "sessio_id")
    private String sessionId;

    @Column(name = "valid_fins")
    private Instant validUntil;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void applyDefaults() {
        if (createdAt == null) createdAt = Instant.now();
    }

    public boolean isUsableAt(Instant moment) {
        return sessionId != null && validUntil != null && moment.isBefore(validUntil);
    }
}
