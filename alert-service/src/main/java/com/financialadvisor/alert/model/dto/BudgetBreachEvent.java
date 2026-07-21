package com.financialadvisor.alert.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.financialadvisor.alert.model.enums.AlertType;
import com.financialadvisor.alert.model.enums.Category;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * Consumed from budget-breach-queue.fifo
 * Published by budget-service when spending crosses a threshold.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class BudgetBreachEvent {
    private String userId;
    private Category category;
    private BigDecimal limitAmount;
    private BigDecimal spentAmount;
    private double percentage;
    private AlertType alertType;
    private boolean goalUpdated;  // signals alert-service to supersede old alerts
}