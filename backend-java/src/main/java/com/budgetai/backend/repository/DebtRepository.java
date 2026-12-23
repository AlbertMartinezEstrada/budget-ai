package com.budgetai.backend.repository;

import com.budgetai.backend.model.Category;
import com.budgetai.backend.model.Debt;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Set;

@Repository
public interface DebtRepository extends JpaRepository<Debt, Long> {

    List<Debt> findAllByOrderByDateDesc();

    @Query("SELECT count(debt) FROM Debt debt WHERE debt.category.id IN :categoryIds")
    long countByCategories(@Param("categoryIds") Set<Long> categoryIds);

    /** La quota es reserva a una fulla: si la categoria passa a ser un grup, la reserva va a la subcategoria. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE Debt debt SET debt.category = :target WHERE debt.category.id = :sourceId")
    void moveToCategory(@Param("sourceId") Long sourceId, @Param("target") Category target);
}
