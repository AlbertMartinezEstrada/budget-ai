package com.budgetai.backend.repository;

import com.budgetai.backend.model.Account;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AccountRepository extends JpaRepository<Account, Long> {
    List<Account> findByActiveTrue();
    /** El primer que es va crear: res no impedeix que n'hi hagi dos amb el mateix nom. */
    Optional<Account> findFirstByNameOrderById(String name);
}
