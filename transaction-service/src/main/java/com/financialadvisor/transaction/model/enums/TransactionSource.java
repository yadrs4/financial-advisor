package com.financialadvisor.transaction.model.enums;

public enum TransactionSource {
    MANUAL,
    CSV_IMPORT,
    PLAID_SYNC_LIVE,
    PLAID_SYNC,
    SEEDING,
    RECOVERY
}