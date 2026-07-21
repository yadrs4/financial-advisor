package com.financialadvisor.transaction.model.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InternalTransactionResponse {
    private UUID id;
    private UUID userId;
    private String description;
    private BigDecimal amount;
    private String type;
    private String category;
    private String categorizationStatus;
    private LocalDate date;
}