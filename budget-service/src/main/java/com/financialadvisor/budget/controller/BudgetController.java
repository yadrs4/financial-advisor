package com.financialadvisor.budget.controller;

import com.financialadvisor.budget.model.request.BudgetGoalRequest;
import com.financialadvisor.budget.model.request.BulkReversalRequest;
import com.financialadvisor.budget.model.response.BudgetGoalResponse;
import com.financialadvisor.budget.model.response.BudgetProgressResponse;
import com.financialadvisor.budget.service.BudgetService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;

import java.util.List;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/budgets")
@RequiredArgsConstructor
public class BudgetController {

    private final BudgetService budgetService;
    @Value("${internal.secret}")
    private String expectedSecret;

    @PostMapping
    public ResponseEntity<BudgetGoalResponse> create(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType,
            @Valid @RequestBody BudgetGoalRequest request) {
        log.debug("POST /api/budgets — userId={}, userType={}", userId, userType);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(budgetService.create(userId, request));
    }

    @GetMapping
    public ResponseEntity<List<BudgetGoalResponse>> getAll(
            @RequestHeader("X-User-Id") String userId) {
        log.debug("GET /api/budgets — userId={}", userId);
        return ResponseEntity.ok(budgetService.getAll(userId));
    }

    @GetMapping("/{goalId}")
    public ResponseEntity<BudgetGoalResponse> getById(
            @RequestHeader("X-User-Id") String userId,
            @PathVariable UUID goalId) {
        log.debug("GET /api/budgets/{} — userId={}", goalId, userId);
        return ResponseEntity.ok(budgetService.getById(userId, goalId));
    }

    @PutMapping("/{goalId}")
    public ResponseEntity<BudgetGoalResponse> update(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType,
            @PathVariable UUID goalId,
            @Valid @RequestBody BudgetGoalRequest request) {
        log.debug("PUT /api/budgets/{} — userId={}, userType={}", goalId, userId, userType);
        return ResponseEntity.ok(budgetService.update(userId, goalId, request));
    }

    @DeleteMapping("/{goalId}")
    public ResponseEntity<Void> delete(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType,
            @PathVariable UUID goalId) {
        log.debug("DELETE /api/budgets/{} — userId={}, userType={}", goalId, userId, userType);
        budgetService.delete(userId, goalId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/progress")
    public ResponseEntity<List<BudgetProgressResponse>> getProgress(
            @RequestHeader("X-User-Id") String userId) {
        log.debug("GET /api/budgets/progress — userId={}", userId);
        return ResponseEntity.ok(budgetService.getProgress(userId));
    }

    @DeleteMapping("/internal/spend/{transactionId}")
    public ResponseEntity<Void> removeSpend(
            @PathVariable UUID transactionId,
            @RequestHeader("X-Internal-Secret") String internalSecret) {

        if (internalSecret == null || constantTimeEquals(internalSecret, expectedSecret)) {
            log.warn("Unauthorized internal call for transactionId={}", transactionId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }

        log.info("Internal spend removal: transactionId={}", transactionId);
        budgetService.removeSpend(transactionId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/internal/spend/{transactionId}")
    public ResponseEntity<Void> updateSpend(
            @PathVariable UUID transactionId,
            @RequestParam String userId,
            @RequestParam String type,
            @RequestParam String date,
            @RequestParam BigDecimal amount,
            @RequestHeader("X-Internal-Secret") String internalSecret) {

        if (internalSecret == null || constantTimeEquals(internalSecret, expectedSecret)) {
            log.warn("Unauthorized internal call for /internal/spend transactionId={}", transactionId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }

        log.info("Internal spend update: transactionId={}", transactionId);
        budgetService.updateSpendForEdit(transactionId, userId, type, date, amount);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/internal/lookup")
    public ResponseEntity<List<BudgetProgressResponse>> getProgressInternal(
            @RequestParam String userId,
            @RequestHeader("X-Internal-Secret") String internalSecret) {

        if (internalSecret == null || constantTimeEquals(internalSecret, expectedSecret)) {
            log.warn("Unauthorized internal call for userId={}", userId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }

        log.info("Internal budget progress lookup: userId={}", userId);
        return ResponseEntity.ok(budgetService.getProgress(userId));
    }

    @PostMapping("/internal/bulk-purge")
    public ResponseEntity<Void> bulkPurgeSpendData(
            @RequestBody BulkReversalRequest request,
            @RequestHeader("X-Internal-Secret") String internalSecret) {

        if (internalSecret == null || constantTimeEquals(internalSecret, expectedSecret)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }

        budgetService.bulkPurgeSpendData(request.getUserId(), request.getCutoff());
        return ResponseEntity.noContent().build();
    }

    /**
     * Internal — called manually or by ops tooling after DLQ replay or
     * suspected spend_summary corruption. Rebuilds spend_summary for a
     * given user+month from transaction-service's source-of-truth data.

     * Not exposed through gateway — internal network only.
     */
    @PostMapping("/internal/reconcile")
    public ResponseEntity<Void> reconcile(
            @RequestParam String userId,
            @RequestParam String month,
            @RequestHeader("X-Internal-Secret") String internalSecret) {

        if (internalSecret == null || constantTimeEquals(internalSecret, expectedSecret)) {
            log.warn("Unauthorized reconcile attempt: userId={} month={}", userId, month);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal secret");
        }

        log.info("Reconcile requested: userId={} month={}", userId, month);
        budgetService.reconcileSpendSummary(userId, month);
        return ResponseEntity.noContent().build();
    }

    private boolean constantTimeEquals(String a, String b) {
        return !java.security.MessageDigest.isEqual(
                a.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                b.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}