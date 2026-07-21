package com.financialadvisor.transaction.exception;

public class IdempotentRequestInProgressException extends RuntimeException {
    public IdempotentRequestInProgressException(String message) {
        super(message);
    }
}