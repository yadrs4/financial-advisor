package com.financialadvisor.transaction.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Instant;
import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 404 — Transaction not found
     */
    @ExceptionHandler(TransactionNotFoundException.class)
    public Mono<ProblemDetail> handleNotFound(TransactionNotFoundException ex) {
        return Mono.just(buildProblem(
                HttpStatus.NOT_FOUND, ex.getMessage(), "/errors/not-found", "Transaction Not Found"));
    }

    /**
     * 400 — Validation errors (@Valid)
     */
    @ExceptionHandler(WebExchangeBindException.class)
    public Mono<ProblemDetail> handleValidation(WebExchangeBindException ex) {
        String errors = ex.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .collect(Collectors.joining(", "));

        return Mono.just(buildProblem(
                HttpStatus.BAD_REQUEST, errors, "/errors/validation", "Validation Failed"));
    }

    /**
     * 400 — Invalid CSV or argument
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public Mono<ProblemDetail> handleIllegalArgument(IllegalArgumentException ex) {
        return Mono.just(buildProblem(
                HttpStatus.BAD_REQUEST, ex.getMessage(), "/errors/bad-request", "Bad Request"));
    }

    /**
     * 422 — Idempotency-Key reused with a different request body
     */
    @ExceptionHandler(IdempotencyKeyReuseException.class)
    public Mono<ProblemDetail> handleIdempotencyReuse(IdempotencyKeyReuseException ex) {
        return Mono.just(buildProblem(
                HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage(),
                "/errors/idempotency-key-reuse", "Idempotency Key Reused"));
    }

    /**
     * 409 — A request with this Idempotency-Key is still being processed
     */
    @ExceptionHandler(IdempotentRequestInProgressException.class)
    public Mono<ProblemDetail> handleIdempotentInProgress(IdempotentRequestInProgressException ex) {
        return Mono.just(buildProblem(
                HttpStatus.CONFLICT, ex.getMessage(),
                "/errors/idempotent-request-in-progress", "Request Already In Progress"));
    }

    /**
     * 500 — Unexpected errors
     */
    @ExceptionHandler(Exception.class)
    public Mono<ProblemDetail> handleGeneric(Exception ex) {
        log.error("Unexpected error", ex);
        return Mono.just(buildProblem(
                HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred",
                "/errors/internal", "Internal Server Error"));
    }

    /**
     * Shared construction for every handler above — type/title/timestamp
     * were previously duplicated four separate times; this is the one
     * place that shape is defined now.
     */
    private ProblemDetail buildProblem(HttpStatus status, String detail, String typePath, String title) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(typePath));
        problem.setTitle(title);
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    @ExceptionHandler(TransactionConflictException.class)
    public Mono<ProblemDetail> handleTransactionConflict(TransactionConflictException ex) {
        return Mono.just(buildProblem(
                HttpStatus.CONFLICT, ex.getMessage(), "/errors/transaction-conflict", "Transaction Conflict"));
    }
}