package com.budgetai.backend.repository;

import com.budgetai.backend.model.BankAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BankAccountRepository extends JpaRepository<BankAccount, Long> {

    Optional<BankAccount> findByIdentifier(String identifier);

    Optional<BankAccount> findByAccountId(Long accountId);

    List<BankAccount> findByConnectionIdOrderById(Long connectionId);

    List<BankAccount> findByAccountIsNotNullOrderById();

    long countByConnectionId(Long connectionId);
}
