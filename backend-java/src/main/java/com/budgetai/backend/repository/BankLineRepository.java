package com.budgetai.backend.repository;

import com.budgetai.backend.model.BankLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BankLineRepository extends JpaRepository<BankLine, Long> {

    List<BankLine> findByBankAccountIdOrderByDateDescIdDesc(Long bankAccountId);

    long countByBankAccountIdAndStatus(Long bankAccountId, BankLine.Status status);
}
