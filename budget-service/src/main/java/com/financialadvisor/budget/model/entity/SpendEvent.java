package com.financialadvisor.budget.model.entity;

import com.financialadvisor.budget.model.enums.Category;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Event log — records every transaction processed by budget-service.
 * Serves two purposes:
 *   1. Deduplication — prevents double-counting on SQS retry (PRIMARY KEY on transactionId)
 *   2. Reversal data — stores enough info to subtract from spend_summary on transaction delete
 */
@Entity
@Table(name = "spend_events")
@Getter
@NoArgsConstructor
public class SpendEvent {

    @Id
    private UUID transactionId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Category category;

    @Column(nullable = false)
    private String month;  // format: 2026-06

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(name = "processed_at", updatable = false)
    private LocalDateTime processedAt;

    public SpendEvent(UUID transactionId, String userId,
                      Category category, String month, BigDecimal amount) {
        this.transactionId = transactionId;
        this.userId = userId;
        this.category = category;
        this.month = month;
        this.amount = amount;
        this.processedAt = LocalDateTime.now();
    }
}