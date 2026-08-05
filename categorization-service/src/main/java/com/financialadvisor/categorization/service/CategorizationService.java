package com.financialadvisor.categorization.service;

import com.financialadvisor.categorization.client.TransactionServiceClient;
import com.financialadvisor.categorization.model.dto.TransactionCategorizationMessage;
import com.financialadvisor.categorization.model.enums.Category;
import com.financialadvisor.categorization.publisher.BudgetQueuePublisher;
import com.financialadvisor.categorization.service.ClaudeAiService.CategorizationRequest;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

@Slf4j
@Service
@RequiredArgsConstructor
public class CategorizationService {

    private final ClaudeAiService claudeAiService;
    private final TransactionServiceClient transactionServiceClient;
    private final BudgetQueuePublisher budgetQueuePublisher;

    // Bounded pool for write-back fan-out — sized generously above the
    // 30-item background batch cap so a full batch can run entirely in
    // parallel without queueing behind itself.
    private final ExecutorService writeBackExecutor = Executors.newFixedThreadPool(20);

    @PreDestroy
    public void shutdown() {
        writeBackExecutor.shutdown();
        try {
            if (!writeBackExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                writeBackExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            writeBackExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Single-transaction path — the exact shape a manual "Add Transaction"
     * or a lone background-flush-of-one takes. Distinct from categorizeBatch,
     * not a size-1 call into it: avoids wrapping/unwrapping a one-item list
     * just to satisfy a batch-shaped signature, and keeps the two genuinely
     * different Claude call shapes visible at the call site instead of
     * hidden behind a size check three layers down.
     */
    public Set<UUID> categorizeSingle(TransactionCategorizationMessage message) {
        if ("INCOME".equalsIgnoreCase(message.getType())) {
            return writeBackIncome(message) ? Set.of(message.getTransactionId()) : Set.of();
        }

        log.info("Categorizing single transactions via Claude");
        CategorizationRequest request = new CategorizationRequest(
                message.getTransactionId(), message.getDescription(), message.getAmount().toPlainString());

        Category category = claudeAiService.categorizeSingle(request);
        if (category == null) {
            log.warn("No categorization result for transactionId={} — Claude call failed, leaving for SQS retry",
                    message.getTransactionId());
            return Set.of(); // nothing learned — leave unprocessed, SQS retries
        }

        return writeBackExpense(message, category) ? Set.of(message.getTransactionId()) : Set.of();
    }

    /**
     * Categorizes a batch of messages and returns the transactionIds that
     * were fully processed end to end — INCOME messages via a direct
     * write-back (no Claude call), everything else via one shared Claude
     * batch call followed by per-transaction write-back and budget-queue
     * publish.
     * The consumer uses this set to decide which individual SQS
     * messages are safe to delete; anything not in this set is left alone
     * and retried via SQS's own visibility timeout, exactly as a
     * single-message failure already worked —
     * whether that's one transaction's write-back failing, one transaction
     * missing from a truncated Claude response, or the entire Claude call
     * failing outright (in which case every expense message in this batch
     * is left unprocessed, though any INCOME messages that already
     * succeeded earlier in this same call are still returned and deleted).
     */
    public Set<UUID> categorizeBatch(List<TransactionCategorizationMessage> messages) {
        if (messages.isEmpty()) {
            return Set.of();
        }

        // Thread-safe by construction, not by discipline — every writer
        // just calls .add(), no external synchronization needed.
        Set<UUID> succeeded = ConcurrentHashMap.newKeySet();

        List<TransactionCategorizationMessage> incomeMessages = messages.stream()
                .filter(m -> "INCOME".equalsIgnoreCase(m.getType()))
                .toList();

        List<TransactionCategorizationMessage> expenseMessages = messages.stream()
                .filter(m -> !"INCOME".equalsIgnoreCase(m.getType()))
                .toList();

        // INCOME write-backs: independent per-transaction, same safety
        // reasoning as expense write-backs below — parallelized for the
        // same reason, not left sequential just because it's usually a
        // smaller list.
        runParallel(incomeMessages, message -> {
            if (writeBackIncome(message)) {
                succeeded.add(message.getTransactionId());
            }
        });

        if (!expenseMessages.isEmpty()) {
            log.info("Batch-categorizing {} transactions via Claude", expenseMessages.size());

            List<CategorizationRequest> requests = expenseMessages.stream()
                    .map(m -> new CategorizationRequest(
                            m.getTransactionId(), m.getDescription(), m.getAmount().toPlainString()))
                    .toList();

            Map<UUID, Category> categorized = claudeAiService.categorizeBatch(requests);

            // Each write-back is an independent UPDATE keyed by its own
            // transactionId, plus an independent queue publish — no
            // shared row, no read-then-decide step, nothing to race.
            // Safe to fan out fully in parallel.
            runParallel(expenseMessages, message -> {
                Category category = categorized.get(message.getTransactionId());
                if (category == null) {
                    log.warn("No categorization result for transactionId={} — likely truncated from batch, " +
                            "leaving for SQS retry", message.getTransactionId());
                    return;
                }
                if (writeBackExpense(message, category)) {
                    succeeded.add(message.getTransactionId());
                }
            });
        }

        return succeeded;
    }

    /**
     * Fans a list of independent per-message actions out across the
     * shared write-back pool and blocks until all complete. "Independent"
     * is the load-bearing word — this must never be used for work that
     * reads shared state before deciding what to write.
     */
    private <T> void runParallel(List<T> items, Consumer<T> action) {
        List<CompletableFuture<Void>> futures = items.stream()
                .map(item -> CompletableFuture.runAsync(() -> action.accept(item), writeBackExecutor))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    /**
     * Shared by categorizeSingle and categorizeBatch — an INCOME
     * transaction never touches Claude, but still needs the same
     * write-back-and-report-success shape either path expects.
     */
    private boolean writeBackIncome(TransactionCategorizationMessage message) {
        try {
            log.info("Skipping Claude for INCOME transaction id={}", message.getTransactionId());
            transactionServiceClient.updateCategory(
                    message.getTransactionId(), message.getUserIdAsUUID(), Category.INCOME.name());
            return true;
        } catch (Exception e) {
            log.error("Failed to write back INCOME category for transactionId={}: {}",
                    message.getTransactionId(), e.getMessage());
            return false;
        }
    }

    /**
     * Shared by categorizeSingle and categorizeBatch — once a real
     * category exists (from either Claude call shape), writing it back
     * and publishing to budget-queue is identical either way.
     */
    private boolean writeBackExpense(TransactionCategorizationMessage message, Category category) {
        try {

            // 1. Tell transaction-service (source of truth) to update the record
            transactionServiceClient.updateCategory(
                    message.getTransactionId(), message.getUserIdAsUUID(), category.name());

            // 2. Publish to budget-queue for spend tracking
            budgetQueuePublisher.publish(message, category);

            return true;
        } catch (Exception e) {
            log.error("Failed to complete write-back for transactionId={}: {}",
                    message.getTransactionId(), e.getMessage());
            return false;
        }
    }
}