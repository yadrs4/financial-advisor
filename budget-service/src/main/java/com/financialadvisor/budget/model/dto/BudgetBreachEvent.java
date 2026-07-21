package com.financialadvisor.budget.model.dto;

import com.financialadvisor.budget.model.enums.AlertType;
import com.financialadvisor.budget.model.enums.Category;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * Published to budget-breach-queue.fifo when spending exceeds warning/exceeded threshold.
 * Consumed by alert-service.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BudgetBreachEvent {
    private String userId;
    private Category category;
    private BigDecimal limitAmount;
    private BigDecimal spentAmount;
    private double percentage;
    private AlertType alertType;
    private boolean goalUpdated;  // true when triggered by goal create/update; false when triggered by a new transaction
}