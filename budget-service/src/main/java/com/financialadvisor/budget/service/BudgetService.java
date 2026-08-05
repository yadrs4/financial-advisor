package com.financialadvisor.budget.service;

import com.financialadvisor.budget.client.TransactionServiceClient;
import com.financialadvisor.budget.model.dto.TransactionDetailDto;
import com.financialadvisor.budget.model.dto.TransactionEvent;
import com.financialadvisor.budget.model.entity.BudgetGoal;
import com.financialadvisor.budget.model.entity.SpendEvent;
import com.financialadvisor.budget.model.entity.SpendSummary;
import com.financialadvisor.budget.model.enums.AlertType;
import com.financialadvisor.budget.model.enums.Category;
import com.financialadvisor.budget.model.request.BudgetGoalRequest;
import com.financialadvisor.budget.model.response.BudgetGoalResponse;
import com.financialadvisor.budget.model.response.BudgetProgressResponse;
import com.financialadvisor.budget.publisher.InsightTouchPublisher;
import com.financialadvisor.budget.repository.BudgetGoalRepository;
import com.financialadvisor.budget.repository.SpendEventRepository;
import com.financialadvisor.budget.repository.SpendSummaryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class BudgetService {

    private final BudgetGoalRepository budgetGoalRepository;
    private final SpendSummaryRepository spendSummaryRepository;
    private final SpendEventRepository spendEventRepository;
    private final InsightTouchPublisher insightTouchPublisher;
    private final BudgetCheckService budgetCheckService;
    private final TransactionServiceClient transactionServiceClient;


    public BudgetGoalResponse create(String userId, BudgetGoalRequest request) {
        if (budgetGoalRepository.existsByUserIdAndCategory(userId, request.getCategory())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Budget goal already exists for category: " + request.getCategory());
        }

        BudgetGoal goal = new BudgetGoal();
        goal.setUserId(userId);
        goal.setCategory(request.getCategory());
        goal.setLimitAmount(request.getLimitAmount());
        goal.setWarningThreshold(request.getWarningThreshold());

        BudgetGoal saved = budgetGoalRepository.save(goal);

        // A new goal existing at all changes what insight-service should
        // reason about ("no budget tracked for this category" -> "here's the
        // limit"), independent of whether a breach happened to fire.
        insightTouchPublisher.publish(userId);

        checkExistingSpendAgainstGoal(saved);

        return toResponse(saved);
    }

    /**
     * After a goal is created or its limit/threshold changes, spend that
     * already existed this month can immediately put the goal in a
     * breached state — with no new transaction involved. Reuses
     * BudgetCheckService's threshold comparison so the same math and the
     * same BudgetBreachPublisher path handle this case as handle a
     * transaction-triggered breach.
     */
    private void checkExistingSpendAgainstGoal(BudgetGoal goal) {
        String currentMonth = YearMonth.now().toString();

        // Synthetic event — no real transaction triggered this check
        TransactionEvent syntheticEvent = new TransactionEvent(
                UUID.randomUUID(),          // transactionId — used only for SQS dedup ID downstream
                goal.getUserId(),
                goal.getCategory().name(),
                BigDecimal.ZERO,            // amount — not read by the threshold check itself
                "EXPENSE",
                LocalDate.now().toString()  // date — not read downstream, kept non-null for safety
        );

        budgetCheckService.checkThresholdAndPublish(goal, currentMonth, syntheticEvent, true); //goalUpdated=true
    }

    public List<BudgetGoalResponse> getAll(String userId) {
        return budgetGoalRepository.findByUserId(userId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    public BudgetGoalResponse getById(String userId, UUID goalId) {
        return budgetGoalRepository.findByIdAndUserId(goalId, userId)
                .map(this::toResponse)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Budget goal not found: " + goalId));
    }

    public BudgetGoalResponse update(String userId, UUID goalId, BudgetGoalRequest request) {
        BudgetGoal goal = budgetGoalRepository.findByIdAndUserId(goalId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Budget goal not found: " + goalId));

        goal.setLimitAmount(request.getLimitAmount());
        goal.setWarningThreshold(request.getWarningThreshold());

        BudgetGoal saved = budgetGoalRepository.save(goal);
        insightTouchPublisher.publish(userId);
        checkExistingSpendAgainstGoal(saved);

        return toResponse(saved);
    }

    public void delete(String userId, UUID goalId) {
        BudgetGoal goal = budgetGoalRepository.findByIdAndUserId(goalId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Budget goal not found: " + goalId));

        budgetGoalRepository.delete(goal);

        // Without this, Claude keeps reasoning about a budget goal that no
        // longer exists until the cache naturally expires on its own.
        insightTouchPublisher.publish(userId);
    }

    public List<BudgetProgressResponse> getProgress(String userId) {
        String currentMonth = YearMonth.now().toString();

        return budgetGoalRepository.findByUserId(userId)
                .stream()
                .map(goal -> {
                    BigDecimal spent = spendSummaryRepository
                            .findByUserIdAndCategoryAndMonth(
                                    userId, goal.getCategory(), currentMonth)
                            .map(SpendSummary::getTotalSpent)
                            .orElse(BigDecimal.ZERO);

                    return buildProgress(goal, spent);
                })
                .toList();
    }

    private BudgetProgressResponse buildProgress(BudgetGoal goal, BigDecimal spent) {
        double percentage = spent.compareTo(BigDecimal.ZERO) == 0 ? 0 :
                spent.divide(goal.getLimitAmount(), 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .doubleValue();

        AlertType status = percentage >= 100 ? AlertType.BUDGET_EXCEEDED
                : percentage >= goal.getWarningThreshold() ? AlertType.BUDGET_WARNING
                  : null;

        return BudgetProgressResponse.builder()
                .goalId(goal.getId())
                .category(goal.getCategory())
                .limitAmount(goal.getLimitAmount())
                .spentAmount(spent)
                .percentage(Math.round(percentage * 100.0) / 100.0)
                .status(status)
                .build();
    }

    private BudgetGoalResponse toResponse(BudgetGoal goal) {
        return BudgetGoalResponse.builder()
                .id(goal.getId())
                .category(goal.getCategory())
                .limitAmount(goal.getLimitAmount())
                .warningThreshold(goal.getWarningThreshold())
                .build();
    }

    @Transactional
    public void removeSpend(UUID transactionId) {
        spendEventRepository.findById(transactionId)
                .ifPresent(processed -> {
                    log.info("Reversing spend: transactionId={} userId={} category={} amount={}",
                            transactionId, processed.getUserId(),
                            processed.getCategory(), processed.getAmount());

                    spendSummaryRepository.subtractSpend(
                            processed.getUserId(),
                            processed.getCategory().name(),
                            processed.getMonth(),
                            processed.getAmount()
                    );

                    spendEventRepository.deleteById(transactionId);

                    insightTouchPublisher.publish(processed.getUserId());

                    log.info("Spend reversed for transactionId={}", transactionId);
                });
    }


    @Transactional
    public void bulkPurgeSpendData(String userId, LocalDate cutoff) {
        String cutoffMonth = YearMonth.from(cutoff).toString(); // "2026-06-01" → "2026-06"

        int deletedSummaryRows = spendSummaryRepository.deleteByUserIdAndMonthBefore(userId, cutoffMonth);
        int deletedEvents = spendEventRepository.deleteByUserIdAndMonthBefore(userId, cutoffMonth);

        log.info("Bulk-purged spend data for userId={}: {} spend_summary rows, {} spend_events rows removed",
                userId, deletedSummaryRows, deletedEvents);
    }

    /**
     * Called by the internal /internal/spend/{transactionId} PUT endpoint —
     * an edit where the description didn't change, so no re-categorization
     * fires and nothing else would ever notify budget-service that the
     * amount, date, or type changed. Thin delegate, same pattern as
     * checkExistingSpendAgainstGoal above — the actual logic lives in
     * BudgetCheckService since it shares the delta-update mechanics with
     * check()'s own handleUpdate path.
     */
    public void updateSpendForEdit(UUID transactionId, String userId, String type, String date, BigDecimal amount) {
        budgetCheckService.updateSpendForEdit(transactionId, userId, type, date, amount);
    }



    @Transactional
    public void reconcileSpendSummary(String userId, String month) {
        log.info("Starting reconciliation: userId={} month={}", userId, month);

        List<TransactionDetailDto> transactions = transactionServiceClient
                .getTransactionDetails(userId, month);

        // Filter EXPENSE + COMPLETED only — same criteria as BudgetCheckService
        List<TransactionDetailDto> expenses = transactions.stream()
                .filter(tx -> "EXPENSE".equalsIgnoreCase(tx.getType())
                        && !"PENDING".equalsIgnoreCase(tx.getCategory()))
                .toList();

        // Wipe both tables for this user+month — full rebuild from source of truth
        spendSummaryRepository.deleteByUserIdAndMonth(userId, month);
        spendEventRepository.deleteByUserIdAndMonth(userId, month);

        // Rebuild spend_events and spend_summary together
        for (TransactionDetailDto tx : expenses) {
            if (!spendEventRepository.existsById(tx.getId())) {
                spendEventRepository.save(new SpendEvent(
                        tx.getId(),
                        userId,
                        Category.valueOf(tx.getCategory()),
                        month,
                        tx.getAmount()
                ));
            }

            spendSummaryRepository.upsertSpend(
                    userId,
                    tx.getCategory(),
                    month,
                    tx.getAmount()
            );
        }

        // Reconciliation exists specifically to fix broken spend_summary data
        // (e.g. after the SQS message-loss incident) — insight-service needs
        // to know the underlying numbers changed just as much as it would
        // for any normal transaction.
        insightTouchPublisher.publish(userId);

        log.info("Reconciled: userId={} month={} transactions={}",
                userId, month, expenses.size());
    }
}