package com.financialadvisor.transaction.model.enums;

public enum CategorizationStatus {
    /**
     * Transaction saved, waiting for AI categorization via SQS.
     */
    PENDING,

    /**
     * AI categorization completed successfully.
     */
    COMPLETED,

    /**
     * AI categorization failed after max retries (moved to DLQ).
     */
    FAILED
}
