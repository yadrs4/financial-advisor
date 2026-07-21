package com.financialadvisor.alert.repository;

import com.financialadvisor.alert.model.entity.Alert;
import com.financialadvisor.alert.model.enums.AlertType;
import com.financialadvisor.alert.model.enums.Category;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AlertRepository extends JpaRepository<Alert, UUID> {

    List<Alert> findByUserIdOrderBySentAtDesc(String userId);

    List<Alert> findByUserIdAndMonthOrderBySentAtDesc(String userId, String month);

    /**
     * Most recent alert for this user+category+month regardless of type.
     * Used to detect limit changes — if incoming limitAmount differs from
     * this alert's limitAmount, the goal was updated since last alert.
     */
    Optional<Alert> findTopByUserIdAndCategoryAndMonthOrderBySentAtDesc(
            String userId, Category category, String month);

    /**
     * WARNING dedup — excludes superseded alerts so a new WARNING can fire
     * after a budget goal limit change.
     */
    boolean existsByUserIdAndCategoryAndMonthAndAlertTypeAndSupersededFalse(
            String userId,
            Category category,
            String month,
            AlertType alertType
    );

    /**
     * EXCEEDED band check — finds highest percentage non-superseded EXCEEDED
     * alert to determine which band was last crossed.
     */
    Optional<Alert> findTopByUserIdAndCategoryAndMonthAndAlertTypeAndSupersededFalseOrderByPercentageDesc(
            String userId,
            Category category,
            String month,
            AlertType alertType
    );

    /**
     * Supersedes all alerts for a user+category+month when a budget goal
     * limit changes. Superseded alerts remain visible in history but are
     * excluded from dedup checks — allowing fresh alerts against the new limit.
     */
    @Modifying
    @Query("UPDATE Alert a SET a.superseded = true " +
            "WHERE a.userId = :userId " +
            "AND a.category = :category " +
            "AND a.month = :month")
    void supersedByUserIdAndCategoryAndMonth(
            @Param("userId") String userId,
            @Param("category") Category category,
            @Param("month") String month
    );
}