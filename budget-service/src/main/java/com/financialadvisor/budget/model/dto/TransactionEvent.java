package com.financialadvisor.budget.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * SQS message consumed from budget-queue.
 * Published by categorization-service after successful categorization.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class TransactionEvent {
    private UUID transactionId;
    private String userId;
    private String category;
    private BigDecimal amount;
    private String type;  // EXPENSE or INCOME
    private String date;
}