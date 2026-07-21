package com.financialadvisor.budget.repository;

import com.financialadvisor.budget.model.entity.SpendSummary;
import com.financialadvisor.budget.model.enums.Category;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpendSummaryRepository extends JpaRepository<SpendSummary, UUID> {

    Optional<SpendSummary> findByUserIdAndCategoryAndMonth(
            String userId, Category category, String month);

    /**
     * Upsert — insert or increment total_spent atomically.
     * Avoids race condition of read-then-write in application layer.
     */
    @Modifying
    @Query(value = """
            INSERT INTO spend_summary (id, user_id, category, month, total_spent, updated_at)
            VALUES (gen_random_uuid(), :userId, :category, :month, :amount, NOW())
            ON CONFLICT (user_id, category, month)
            DO UPDATE SET
                total_spent = spend_summary.total_spent + :amount,
                updated_at  = NOW()
            """, nativeQuery = true)
    void upsertSpend(@Param("userId") String userId,
                     @Param("category") String category,
                     @Param("month") String month,
                     @Param("amount") BigDecimal amount);


    @Modifying
    @Query(value = """
        UPDATE spend_summary
        SET total_spent = GREATEST(total_spent - :amount, 0),
            updated_at  = NOW()
        WHERE user_id  = :userId
          AND category = :category
          AND month    = :month
        """, nativeQuery = true)
    void subtractSpend(@Param("userId") String userId,
                       @Param("category") String category,
                       @Param("month") String month,
                       @Param("amount") BigDecimal amount);

    @Modifying
    @Query(value = """
    DELETE FROM spend_summary
    WHERE user_id = :userId
      AND month   < :cutoffMonth
    """, nativeQuery = true)
    int deleteByUserIdAndMonthBefore(@Param("userId") String userId, @Param("cutoffMonth") String cutoffMonth);

    // Used by reconciliation — wipes existing totals before rebuilding from source
    void deleteByUserIdAndMonth(String userId, String month);

}