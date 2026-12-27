package com.budgetai.backend.repository;

import com.budgetai.backend.model.BankConnection;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BankConnectionRepository extends JpaRepository<BankConnection, Long> {

    Optional<BankConnection> findByPendingState(String pendingState);

    List<BankConnection> findBySessionIdIsNotNullOrderByBankName();

    /** Les que es van començar i no s'han acabat mai d'autoritzar. */
    void deleteBySessionIdIsNullAndCreatedAtBefore(Instant moment);
}
