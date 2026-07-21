package com.financialadvisor.budget.model.response;

import com.financialadvisor.budget.model.enums.AlertType;
import com.financialadvisor.budget.model.enums.Category;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.UUID;

@Data
@Builder
public class BudgetProgressResponse {
    private UUID goalId;
    private Category category;
    private BigDecimal limitAmount;
    private BigDecimal spentAmount;
    private double percentage;
    private AlertType status;  // null = ON_TRACK, WARNING, BUDGET_EXCEEDED
}