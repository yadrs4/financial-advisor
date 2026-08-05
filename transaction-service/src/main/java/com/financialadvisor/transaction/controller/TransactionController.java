package com.financialadvisor.transaction.controller;

import com.financialadvisor.transaction.client.BudgetServiceClient;
import com.financialadvisor.transaction.model.request.TransactionRequest;
import com.financialadvisor.transaction.model.response.*;
import com.financialadvisor.transaction.service.IdempotencyService;
import com.financialadvisor.transaction.service.TransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/transactions")
@RequiredArgsConstructor
@Tag(name = "Transactions", description = "Manage financial transactions")
public class TransactionController {

    @Value("${internal.secret}")
    private String expectedSecret;

    private final TransactionService transactionService;
    private final BudgetServiceClient budgetServiceClient;
    private final IdempotencyService idempotencyService;


    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add a new transaction",
            description = "Saves transaction immediately with PENDING category. " +
                    "AI categorization happens asynchronously via SQS.")
    public Mono<ResponseEntity<TransactionResponse>> createTransaction(
            @Valid @RequestBody TransactionRequest request,
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

        log.debug("POST /api/transactions — userId={}, userType={}", userId, userType);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return transactionService.createTransaction(request, UUID.fromString(userId))
                    .map(result -> ResponseEntity.status(HttpStatus.CREATED).body(result));
        }

        return idempotencyService.execute(
                UUID.fromString(userId),
                idempotencyKey,
                request,
                TransactionResponse.class,
                () -> transactionService.createTransaction(request, UUID.fromString(userId)),
                HttpStatus.CREATED
        );
    }

    @GetMapping
    @Operation(summary = "List transactions with optional filters")
    public Mono<PagedResponse<TransactionResponse>> getTransactions(
            @RequestHeader("X-User-Id") String userId,
            @Parameter(description = "Page number (0-based)")
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Page size")
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "Filter by type: EXPENSE or INCOME")
            @RequestParam(required = false) String type,
            @Parameter(description = "Filter by category e.g. DINING")
            @RequestParam(required = false) String category,
            @Parameter(description = "Start date (yyyy-MM-dd)")
            @RequestParam(required = false) LocalDate startDate,
            @Parameter(description = "End date (yyyy-MM-dd)")
            @RequestParam(required = false) LocalDate endDate) {

        int safeSize = Math.min(size, 100);
        return transactionService.getTransactions(
                UUID.fromString(userId), page, safeSize, type, category, startDate, endDate);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a single transaction by ID")
    public Mono<TransactionResponse> getTransactionById(
            @PathVariable UUID id,
            @RequestHeader("X-User-Id") String userId) {

        return transactionService.getTransactionById(id, UUID.fromString(userId));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update a transaction",
            description = "If description changes, re-triggers AI categorization.")
    public Mono<TransactionResponse> updateTransaction(
            @PathVariable UUID id,
            @Valid @RequestBody TransactionRequest request,
            @RequestHeader("X-User-Id") String userId) {

        return transactionService.updateTransaction(id, UUID.fromString(userId), request);
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete a transaction")
    public Mono<ResponseEntity<Void>> deleteTransaction(
            @PathVariable UUID id,
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType) {

        log.debug("DELETE /api/transactions/{} — userId={}, userType={}", id, userId, userType);

        return transactionService.deleteTransactionRecord(id, UUID.fromString(userId))
                .then(budgetServiceClient.removeSpend(id))
                .thenReturn(ResponseEntity.noContent().build());
    }

    @GetMapping("/summary")
    @Operation(summary = "Get current month spending summary by category",
            description = "Used by Dashboard pie chart.")
    public Mono<CategorySummaryResponse> getMonthlySummary(
            @RequestHeader("X-User-Id") String userId) {

        return transactionService.getMonthlySummary(UUID.fromString(userId));
    }

    @PostMapping(value = "/import", consumes = MediaType.TEXT_PLAIN_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Mono<ResponseEntity<CsvImportResponse>> importTransactions(
            @RequestBody String csvContent,
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

        log.info("CSV import initiated: userId={}", userId);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return transactionService.importFromCsv(csvContent, UUID.fromString(userId))
                    .map(result -> ResponseEntity.status(HttpStatus.CREATED).body(result));
        }

        return idempotencyService.execute(
                UUID.fromString(userId),
                idempotencyKey,
                csvContent,
                CsvImportResponse.class,
                () -> transactionService.importFromCsv(csvContent, UUID.fromString(userId)),
                HttpStatus.CREATED
        );
    }

    @PutMapping("/internal/category-update")
    @Operation(summary = "Internal — called by categorization-service after AI processing")
    public Mono<Void> updateCategory(
            @RequestParam UUID transactionId,
            @RequestParam UUID userId,
            @RequestParam String category,
            @RequestHeader("X-Internal-Secret") String internalSecret) {

        if (internalSecret == null || constantTimeEquals(internalSecret, expectedSecret)) {
            log.warn("Unauthorized internal call attempt for transactionId={}", transactionId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }

        log.info("Category update received: transactionId={}", transactionId);

        return transactionService.updateCategoryFromInternal(transactionId, userId, category);
    }

    @GetMapping("/internal/transactions")
    public Flux<InternalTransactionResponse> getTransactionsInternal(
            @RequestParam UUID userId,
            @RequestParam LocalDate startDate,
            @RequestParam LocalDate endDate,
            @RequestHeader("X-Internal-Secret") String internalSecret) {

        if (internalSecret == null || constantTimeEquals(internalSecret, expectedSecret)) {
            log.warn("Unauthorized internal call attempt for userId={}", userId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }

        log.info("Internal transaction lookup: userId={}, startDate={}, endDate={}", userId, startDate, endDate);
        return transactionService.getTransactionsForUserBetween(userId, startDate, endDate);
    }

    private boolean constantTimeEquals(String a, String b) {
        return !java.security.MessageDigest.isEqual(
                a.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                b.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}