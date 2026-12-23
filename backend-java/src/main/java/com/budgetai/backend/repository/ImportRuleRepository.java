package com.budgetai.backend.repository;

import com.budgetai.backend.model.ImportRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ImportRuleRepository extends JpaRepository<ImportRule, Long> {
    List<ImportRule> findByActiveTrue();

    long countByCategoryName(String categoryName);

    @Query("SELECT count(rule) FROM ImportRule rule WHERE rule.transferAccount.id = :accountId")
    long countByTransferAccount(@Param("accountId") Long accountId);

    /** La regla guarda el nom de la categoria: si canvia, s'ha de canviar aquí també. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE ImportRule rule SET rule.categoryName = :newName WHERE rule.categoryName = :oldName")
    void renameCategory(@Param("oldName") String oldName, @Param("newName") String newName);
}
