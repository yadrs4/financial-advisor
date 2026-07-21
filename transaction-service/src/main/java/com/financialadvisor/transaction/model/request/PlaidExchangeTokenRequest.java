package com.financialadvisor.transaction.model.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class PlaidExchangeTokenRequest {

    @NotBlank(message = "publicToken is required")
    private String publicToken;
}