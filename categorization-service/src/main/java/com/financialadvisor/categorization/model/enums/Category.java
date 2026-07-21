package com.financialadvisor.categorization.model.enums;

/**
 * Each service owns its own copy — no shared compile-time dependency.
 * Claude is constrained to return only these values.
 */
public enum Category {
    DINING,
    GROCERIES,
    TRANSPORT,
    ENTERTAINMENT,
    UTILITIES,
    HEALTHCARE,
    SHOPPING,
    TRAVEL,
    EDUCATION,
    SUBSCRIPTIONS,
    PERSONAL_CARE,
    OTHER,
    INCOME,
    PENDING   // temporary — assigned by transaction-service on save
}
