package com.financialadvisor.transaction.model.enums;

/**
 * Fixed set of transaction categories.
 * Used by AI categorization — Claude is constrained to return only these values.
 * Also used as the category options in Budget Goals.
 * Each service owns its own copy — no shared compile-time dependency.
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

    /**
     * Temporary value assigned when transaction is first saved.
     * Replaced by real category after AI categorization completes.
     */
    PENDING
}
