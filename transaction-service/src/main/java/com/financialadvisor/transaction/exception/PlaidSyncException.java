package com.financialadvisor.transaction.exception;

import com.financialadvisor.transaction.model.response.PlaidErrorResponse;
import lombok.Getter;

@Getter
public class PlaidSyncException extends RuntimeException {
    private final PlaidErrorResponse plaidError;

    public PlaidSyncException(PlaidErrorResponse plaidError) {
        super("Plaid sync failed: " + plaidError.getError_code());
        this.plaidError = plaidError;
    }
}