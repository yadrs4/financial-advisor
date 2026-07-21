package com.financialadvisor.categorization.exception;

public class ClaudeApiUnavailableException extends RuntimeException {
    public ClaudeApiUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}