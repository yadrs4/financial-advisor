package com.financialadvisor.transaction.model.response;

import com.financialadvisor.transaction.model.enums.TransactionSource;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Event published to SQS categorization-queue after a transaction is saved.
 * Consumed by categorization-service to trigger AI category assignment.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CategorizationEvent {

    private UUID transactionId;
    private UUID userId;
    private String description;
    private BigDecimal amount;
    private String type;
    private LocalDate date;
    private TransactionSource source; // new — drives the consumer's batching policy

}
