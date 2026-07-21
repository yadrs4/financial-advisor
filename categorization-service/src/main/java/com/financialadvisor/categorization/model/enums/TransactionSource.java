package com.financialadvisor.categorization.model.enums;

public enum TransactionSource {
    MANUAL,       // UI "Add Transaction" — latency-sensitive, user watching
    CSV_IMPORT,   // latency-sensitive, but capped at 10/batch
    PLAID_SYNC,   // scheduled background sync — nobody watching
    PLAID_SYNC_LIVE, // user-triggered: connect, reconnect, repair — latency-sensitive
    SEEDING,       // background — same as Plaid sync
    RECOVERY  // stuck >24h and republished — treated as background-batchable,
    // regardless of original source, since nothing's watching by this point
}