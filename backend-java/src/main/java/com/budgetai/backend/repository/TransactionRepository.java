package com.budgetai.backend.repository;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Transaction;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TransactionRepository extends JpaRepository<Transaction, Long>, JpaSpecificationExecutor<Transaction> {

    List<Transaction> findAllByOrderByDateDesc();

    /**
     * Per comprovar duplicats. Pot tornar més d'una fila per hash: la mateixa
     * línia pot estar desada en dos comptes.
     */
    List<Transaction> findByVerificationHashIn(Collection<String> hashes);

    long countByAccountId(Long accountId);

    long countByCategoryId(Long categoryId);

    /**
     * Moviments d'un deute, del més antic al més recent.
     *
     * Consulta escrita i no derivada del nom: amb findByDebtId, Spring Data
     * troba el getter getDebtId() —el que exposa "deute_id" al JSON—, el pren
     * per un camp i Hibernate no arrenca perquè la columna no existeix.
     */
    @Query("SELECT transaction FROM Transaction transaction WHERE transaction.debt.id = :debtId ORDER BY transaction.date ASC")
    List<Transaction> findByDebtOrderedByDate(@Param("debtId") Long debtId);

    /**
     * Moviments d'un compte que podrien ser l'altra pota d'un traspàs: el
     * mateix import, entre dues dates, que no són cap traspàs ni van a cap
     * deute. El sentit i si estan dividits ho mira qui crida.
     */
    @Query("SELECT transaction FROM Transaction transaction WHERE transaction.account.id = :accountId"
            + " AND transaction.amount = :amount AND transaction.date BETWEEN :fromDate AND :toDate"
            + " AND transaction.counterpartAccount IS NULL AND transaction.debt IS NULL")
    List<Transaction> findPossibleOtherLegs(@Param("accountId") Long accountId,
                                            @Param("amount") java.math.BigDecimal amount,
                                            @Param("fromDate") java.time.LocalDate fromDate,
                                            @Param("toDate") java.time.LocalDate toDate);

    /** Els moviments d'un compte entre dues dates, totes dues incloses. */
    @Query("SELECT transaction FROM Transaction transaction WHERE transaction.account.id = :accountId"
            + " AND transaction.date BETWEEN :fromDate AND :toDate")
    List<Transaction> findByAccountBetween(@Param("accountId") Long accountId,
                                           @Param("fromDate") java.time.LocalDate fromDate,
                                           @Param("toDate") java.time.LocalDate toDate);

    /** Els traspassos que tenen aquest compte a l'altre costat. Escrita per la mateixa raó. */
    @Query("SELECT transaction FROM Transaction transaction WHERE transaction.counterpartAccount.id = :accountId")
    List<Transaction> findTransfersWithCounterpart(@Param("accountId") Long accountId);

    /** Quants moviments tenen una categoria. */
    record CategoryUse(String category, long transactions) {}

    /**
     * Els moviments que ningú ha classificat, del més nou al més antic. Ni els
     * traspassos ni els dividits: la categoria d'un dividit és la de les parts.
     */
    @Query("SELECT transaction FROM Transaction transaction LEFT JOIN transaction.category category"
            + " WHERE (category IS NULL OR category.name = :uncategorized)"
            + " AND transaction.counterpartAccount IS NULL"
            + " AND NOT EXISTS (SELECT part.id FROM TransactionPart part WHERE part.transaction = transaction)"
            + " ORDER BY transaction.date DESC, transaction.id DESC")
    List<Transaction> findUncategorized(@Param("uncategorized") String uncategorized, Pageable page);

    /**
     * Els moviments amb una categoria decidida per l'usuari, l'última decisió primer.
     * Ni els traspassos ni els dividits, com a findUncategorized.
     */
    @Query("SELECT transaction FROM Transaction transaction JOIN FETCH transaction.category category"
            + " LEFT JOIN FETCH transaction.company"
            + " WHERE transaction.categoryDecidedAt IS NOT NULL AND category.name <> :uncategorized"
            + " AND transaction.counterpartAccount IS NULL"
            + " AND NOT EXISTS (SELECT part.id FROM TransactionPart part WHERE part.transaction = transaction)"
            + " ORDER BY transaction.categoryDecidedAt DESC, transaction.date DESC, transaction.id DESC")
    List<Transaction> findDecidedCategories(@Param("uncategorized") String uncategorized);

    /** El mateix criteri que findUncategorized, per a un de sol. */
    @Query("SELECT transaction FROM Transaction transaction LEFT JOIN transaction.category category"
            + " WHERE transaction.id = :id AND (category IS NULL OR category.name = :uncategorized)"
            + " AND transaction.counterpartAccount IS NULL"
            + " AND NOT EXISTS (SELECT part.id FROM TransactionPart part WHERE part.transaction = transaction)")
    Optional<Transaction> findUncategorizedById(@Param("id") Long id, @Param("uncategorized") String uncategorized);

    /** Les categories dels moviments amb aquest text a l'empresa o al concepte, de la més feta servir a la menys. */
    @Query("SELECT new com.budgetai.backend.repository.TransactionRepository$CategoryUse(category.name, count(transaction))"
            + " FROM Transaction transaction JOIN transaction.category category"
            + " LEFT JOIN transaction.company company"
            + " WHERE category.name <> :uncategorized"
            + " AND (locate(lower(:text), lower(company.name)) > 0"
            + " OR locate(lower(:text), lower(transaction.originalConcept)) > 0)"
            + " GROUP BY category.name ORDER BY count(transaction) DESC, category.name")
    List<CategoryUse> findCategoriesUsedFor(@Param("text") String text, @Param("uncategorized") String uncategorized,
                                            Pageable page);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Transaction transaction SET transaction.category = :target, transaction.categoryName = :targetName WHERE transaction.category.id = :sourceId")
    void moveToCategory(@Param("sourceId") Long sourceId, @Param("target") Category target, @Param("targetName") String targetName);
}
