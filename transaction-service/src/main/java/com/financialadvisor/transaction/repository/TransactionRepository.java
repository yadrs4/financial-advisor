package com.financialadvisor.transaction.repository;

import com.financialadvisor.transaction.model.entity.Transaction;
import com.financialadvisor.transaction.model.enums.CategorizationStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Repository
public interface TransactionRepository extends ReactiveCrudRepository<Transaction, UUID> {

    /**
     * List all transactions for a user, newest first.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE user_id = :userId
        ORDER BY date DESC, created_at DESC
        LIMIT :#{#pageable.pageSize} OFFSET :#{#pageable.offset}
        """)
    Flux<Transaction> findByUserId(UUID userId, Pageable pageable);

    /**
     * Total count for pagination.
     */
    @Query("SELECT COUNT(*) FROM transactions WHERE user_id = :userId")
    Mono<Long> countByUserId(UUID userId);

    /**
     * Filter by type (EXPENSE / INCOME).
     */
    @Query("""
        SELECT * FROM transactions
        WHERE user_id = :userId AND type = :type
        ORDER BY date DESC
        LIMIT :#{#pageable.pageSize} OFFSET :#{#pageable.offset}
        """)
    Flux<Transaction> findByUserIdAndType(UUID userId, String type, Pageable pageable);

    /**
     * Filter by category.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE user_id = :userId AND category = :category
        ORDER BY date DESC
        LIMIT :#{#pageable.pageSize} OFFSET :#{#pageable.offset}
        """)
    Flux<Transaction> findByUserIdAndCategory(UUID userId, String category, Pageable pageable);

    /**
     * Filter by date range.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE user_id = :userId
          AND date BETWEEN :startDate AND :endDate
        ORDER BY date DESC
        LIMIT :#{#pageable.pageSize} OFFSET :#{#pageable.offset}
        """)
    Flux<Transaction> findByUserIdAndDateBetween(
            UUID userId, LocalDate startDate, LocalDate endDate, Pageable pageable);

    /**
     * Category breakdown for current month — used by Dashboard chart.
     */
    @Query("""
        SELECT category,
               SUM(amount)  AS amount,
               COUNT(*)     AS count
        FROM   transactions
        WHERE  user_id = :userId
          AND  type    = 'EXPENSE'
          AND  category != 'PENDING'
          AND  DATE_TRUNC('month', date) = DATE_TRUNC('month', CURRENT_DATE)
        GROUP BY category
        ORDER BY amount DESC
        """)
    Flux<CategoryAmountCount> getCategoryBreakdownCurrentMonth(UUID userId);

    /**
     * Total expenses for current month.
     */
    @Query("""
        SELECT COALESCE(SUM(amount), 0)
        FROM   transactions
        WHERE  user_id = :userId
          AND  type    = 'EXPENSE'
          AND  DATE_TRUNC('month', date) = DATE_TRUNC('month', CURRENT_DATE)
        """)
    Mono<BigDecimal> getTotalExpensesCurrentMonth(UUID userId);

    /**
     * Total income for current month.
     */
    @Query("""
        SELECT COALESCE(SUM(amount), 0)
        FROM   transactions
        WHERE  user_id = :userId
          AND  type    = 'INCOME'
          AND  DATE_TRUNC('month', date) = DATE_TRUNC('month', CURRENT_DATE)
        """)
    Mono<BigDecimal> getTotalIncomeCurrentMonth(UUID userId);

    /*Called by insight-service internally*/
    @Query("SELECT * FROM transactions WHERE user_id = :userId AND date >= :sinceDate AND type='EXPENSE' ORDER BY date DESC")
    Flux<Transaction> findByUserIdSince(UUID userId, LocalDate sinceDate);

    /**
     * Find single transaction owned by user — prevents cross-user access.
     * Also the entry point for category updates now: callers fetch via
     * this method, mutate the entity, and call save() to get automatic
     * @Version-based optimistic locking — see
     * TransactionService.updateCategoryFromInternal.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE id = :id AND user_id = :userId
        """)
    Mono<Transaction> findByIdAndUserId(UUID id, UUID userId);

    /**
     * Filtered counts — pagination correctness depends on each filter
     * branch in getTransactions using the SAME predicate for both content
     * and count.
     */
    @Query("SELECT COUNT(*) FROM transactions WHERE user_id = :userId AND type = :type")
    Mono<Long> countByUserIdAndType(UUID userId, String type);

    @Query("SELECT COUNT(*) FROM transactions WHERE user_id = :userId AND category = :category")
    Mono<Long> countByUserIdAndCategory(UUID userId, String category);

    @Query("""
    SELECT COUNT(*) FROM transactions
    WHERE user_id = :userId
      AND date BETWEEN :startDate AND :endDate
    """)
    Mono<Long> countByUserIdAndDateBetween(UUID userId, LocalDate startDate, LocalDate endDate);

    /**
     * Interface projection for category breakdown query result.
     */
    interface CategoryAmountCount {
        String getCategory();
        BigDecimal getAmount();
        Long getCount();
    }

    /**for pending transaction recovery job**/
    Flux<Transaction> findByCategorizationStatusAndCreatedAtBefore(
            CategorizationStatus status,
            LocalDateTime threshold
    );

    Flux<Transaction> findByUserIdAndDateBefore(UUID userId, LocalDate cutoff);
    Mono<Void> deleteAllByUserIdAndDateBefore(UUID userId, LocalDate cutoff);

    /**
     * Filter by date range AND type — used by insight-service's internal
     * lookup, which only wants EXPENSE transactions for AI spend reasoning.
     * No Pageable involved: this is a genuinely unpaginated internal query
     * (a single user, a single month), not "paginated with a large enough
     * ceiling to look unpaginated" — that variant silently truncated past
     * whatever number was chosen, with no error.
     */
    @Query("""
SELECT * FROM transactions
WHERE user_id = :userId
  AND date BETWEEN :startDate AND :endDate
  AND type = :type
ORDER BY date DESC
""")
    Flux<Transaction> findByUserIdAndDateBetweenAndType(
            UUID userId, LocalDate startDate, LocalDate endDate, String type);

}