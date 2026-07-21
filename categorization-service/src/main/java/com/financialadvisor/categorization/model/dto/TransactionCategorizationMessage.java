package com.financialadvisor.categorization.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.financialadvisor.categorization.model.enums.TransactionSource;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class TransactionCategorizationMessage {
    private UUID transactionId;
    private String userId;
    private String description;
    private BigDecimal amount;
    private String type;   // "EXPENSE" or "INCOME"
    private String date;
    private TransactionSource source;

    @JsonIgnore
    public UUID getUserIdAsUUID() {
        return UUID.fromString(userId);
    }
}