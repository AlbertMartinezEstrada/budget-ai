package com.budgetai.backend.repository;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.RecurringTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@Repository
public interface RecurringTransactionRepository extends JpaRepository<RecurringTransaction, Long> {

    List<RecurringTransaction> findByActiveTrue();

    // Escrites i no derivades del nom, com a TransactionRepository.
    /** Els que encara poden crear càrrecs: una versió tancada ja no en farà servir el compte. */
    @Query("SELECT count(recurring) FROM RecurringTransaction recurring WHERE recurring.account.id = :accountId"
            + " AND (recurring.validUntil IS NULL OR recurring.nextDate <= recurring.validUntil)")
    long countByAccount(@Param("accountId") Long accountId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE RecurringTransaction recurring SET recurring.account = NULL WHERE recurring.account.id = :accountId")
    void clearAccount(@Param("accountId") Long accountId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE RecurringTransaction recurring SET recurring.category = :target WHERE recurring.category.id = :sourceId")
    void moveToCategory(@Param("sourceId") Long sourceId, @Param("target") Category target);

    @Query("SELECT count(recurring) FROM RecurringTransaction recurring WHERE recurring.category.id = :categoryId")
    long countByCategory(@Param("categoryId") Long categoryId);

    /** Els d'un sentit que encara es veuen a la llista: una versió tancada no es pot canviar de categoria. */
    @Query("SELECT count(recurring) FROM RecurringTransaction recurring"
            + " WHERE recurring.category.id IN :categoryIds AND recurring.type = :type"
            + " AND (recurring.validUntil IS NULL OR recurring.nextDate <= recurring.validUntil)")
    long countCurrentByCategoriesAndType(@Param("categoryIds") Set<Long> categoryIds, @Param("type") String type);

    // Una versió tancada no genera càrrecs de després del seu tancament: ja
    // els genera la versió que la substitueix.
    @Query("SELECT recurring FROM RecurringTransaction recurring WHERE recurring.active = true AND recurring.nextDate <= :date " +
           "AND (recurring.validUntil IS NULL OR recurring.nextDate <= recurring.validUntil)")
    List<RecurringTransaction> findDueRecurringTransactions(@Param("date") LocalDate date);
}
