package com.financialadvisor.budget.model.response;

import com.financialadvisor.budget.model.enums.Category;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.UUID;

@Data
@Builder
public class BudgetGoalResponse {
    private UUID id;
    private Category category;
    private BigDecimal limitAmount;
    private int warningThreshold;
}