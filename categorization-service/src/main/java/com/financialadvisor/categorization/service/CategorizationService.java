package com.financialadvisor.categorization.service;

import com.financialadvisor.categorization.client.TransactionServiceClient;
import com.financialadvisor.categorization.exception.ClaudeApiUnavailableException;
import com.financialadvisor.categorization.model.dto.TransactionCategorizationMessage;
import com.financialadvisor.categorization.model.enums.Category;
import com.financialadvisor.categorization.publisher.BudgetQueuePublisher;
import com.financialadvisor.categorization.service.ClaudeAiService.CategorizationRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class CategorizationService {

    private final ClaudeAiService claudeAiService;
    private final TransactionServiceClient transactionServiceClient;
    private final BudgetQueuePublisher budgetQueuePublisher;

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

        Set<UUID> succeeded = new HashSet<>();

        List<TransactionCategorizationMessage> incomeMessages = messages.stream()
                .filter(m -> "INCOME".equalsIgnoreCase(m.getType()))
                .toList();

        List<TransactionCategorizationMessage> expenseMessages = messages.stream()
                .filter(m -> !"INCOME".equalsIgnoreCase(m.getType()))
                .toList();

        for (TransactionCategorizationMessage message : incomeMessages) {
            if (writeBackIncome(message)) {
                succeeded.add(message.getTransactionId());
            }
        }

        if (!expenseMessages.isEmpty()) {
            log.info("Batch-categorizing {} transactions via Claude", expenseMessages.size());

            List<CategorizationRequest> requests = expenseMessages.stream()
                    .map(m -> new CategorizationRequest(
                            m.getTransactionId(), m.getDescription(), m.getAmount().toPlainString()))
                    .toList();

            Map<UUID, Category> categorized;
            try {
                categorized = claudeAiService.categorizeBatch(requests);
            } catch (ClaudeApiUnavailableException e) {
                log.error("Claude batch call failed for {} transactions — leaving them (and any already-" +
                                "succeeded INCOME messages in this poll) for SQS retry: {}",
                        expenseMessages.size(), e.getMessage());
                return succeeded; // whatever INCOME messages already succeeded above are still returned/deleted
            }

            for (TransactionCategorizationMessage message : expenseMessages) {
                Category category = categorized.get(message.getTransactionId());
                if (category == null) {
                    log.warn("No categorization result for transactionId={} — likely truncated from batch, " +
                            "leaving for SQS retry", message.getTransactionId());
                    continue;
                }
                if (writeBackExpense(message, category)) {
                    succeeded.add(message.getTransactionId());
                }
            }
        }

        return succeeded;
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