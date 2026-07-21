package com.financialadvisor.budget.model.request;

import com.financialadvisor.budget.model.enums.Category;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class BudgetGoalRequest {

    @NotNull
    private Category category;

    @NotNull
    @DecimalMin("0.01")
    private BigDecimal limitAmount;

    @Min(1) @Max(99)
    private int warningThreshold = 80;
}