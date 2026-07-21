package com.financialadvisor.budget.service;

import com.financialadvisor.budget.model.dto.TransactionEvent;
import com.financialadvisor.budget.model.entity.BudgetGoal;
import com.financialadvisor.budget.model.entity.SpendEvent;
import com.financialadvisor.budget.model.entity.SpendSummary;
import com.financialadvisor.budget.model.enums.AlertType;
import com.financialadvisor.budget.model.enums.Category;
import com.financialadvisor.budget.publisher.BudgetBreachPublisher;
import com.financialadvisor.budget.publisher.InsightTouchPublisher;
import com.financialadvisor.budget.repository.BudgetGoalRepository;
import com.financialadvisor.budget.repository.SpendSummaryRepository;
import com.financialadvisor.budget.repository.SpendEventRepository;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;

@Slf4j
@Service
@RequiredArgsConstructor
public class BudgetCheckService {

    private final BudgetGoalRepository budgetGoalRepository;
    private final SpendSummaryRepository spendSummaryRepository;
    private final SpendEventRepository spendEventRepository;
    private final BudgetBreachPublisher budgetBreachPublisher;
    private final InsightTouchPublisher insightTouchPublisher;

    @Transactional
    public void check(TransactionEvent event) {
        log.debug("getType={}", event.getType());
        if (!"EXPENSE".equalsIgnoreCase(event.getType())) {
            log.debug("Skipping non-EXPENSE transactionId={}", event.getTransactionId());
            return;
        }

        if ("PENDING".equalsIgnoreCase(event.getCategory())) {
            log.debug("Skipping PENDING transactionId={}", event.getTransactionId());
            return;
        }

        Category category;
        try {
            category = Category.valueOf(event.getCategory());
        } catch (IllegalArgumentException e) {
            log.warn("Unknown category '{}' transactionId={} — skipping",
                    event.getCategory(), event.getTransactionId());
            return;
        }

        if (spendEventRepository.existsById(event.getTransactionId())) {
            log.info("Transaction {} already processed — skipping duplicate",
                    event.getTransactionId());
            return;
        }

        String transactionMonth = YearMonth.from(
                LocalDate.parse(event.getDate())
        ).toString();

        // 1. Record this transaction as processed
        spendEventRepository.save(
                new SpendEvent(
                        event.getTransactionId(),
                        event.getUserId(),
                        category,
                        transactionMonth,
                        event.getAmount()
                )
        );

        // 2. Upsert spend_summary — budget-service owns this data
        spendSummaryRepository.upsertSpend(
                event.getUserId(),
                category.name(),
                transactionMonth,
                event.getAmount()
        );

        // 2b. Notify insight-service that this user's spend data changed —
        // fires unconditionally here, before any early returns below, since
        // every successful upsert is a real data change regardless of
        // whether a budget goal exists or a threshold gets crossed.
        insightTouchPublisher.publish(event.getUserId());

        // 3. Skip budget check for past months — alerts only make sense for current month
        String currentMonth = YearMonth.now().toString();
        if (!transactionMonth.equals(currentMonth)) {
            log.debug("Skipping budget check for past month={} transactionId={}",
                    transactionMonth, event.getTransactionId());
            return;
        }

        // 4. Check if user has a budget goal for this category
        var goalOpt = budgetGoalRepository
                .findByUserIdAndCategory(event.getUserId(), category);

        if (goalOpt.isEmpty()) {
            log.debug("No budget goal for userId={} category={} — spend tracked, no check needed",
                    event.getUserId(), category);
            return;
        }

        checkThresholdAndPublish(goalOpt.get(), transactionMonth, event ,false);//goalUpdated=false
    }

    /**
     * Compares current spend against a goal's limit/warning threshold and
     * publishes a breach event if crossed. Shared by two callers:
     *   1. check() above — after a new transaction lands in spend_summary
     *   2. BudgetService.create()/update() — after a goal is added or its
     *      limit/threshold changes, since spend that already existed before
     *      the goal existed (or before the limit changed) can immediately
     *      put the goal in a breached state with no new transaction involved.

     * The TransactionEvent parameter is only needed for
     * BudgetBreachPublisher.publish()'s existing signature (it reads
     * userId/category/transactionId from it) — for the create/update path,
     * this is a synthetic event built from the goal itself, not a real
     * transaction.
     */
    public void checkThresholdAndPublish(BudgetGoal goal, String month, TransactionEvent event,boolean goalUpdated) {

        // 5. Get updated total from spend_summary
        BigDecimal totalSpent = spendSummaryRepository
                .findByUserIdAndCategoryAndMonth(event.getUserId(), goal.getCategory(), month)
                .map(SpendSummary::getTotalSpent)
                .orElse(BigDecimal.ZERO);

        double percentage = totalSpent
                .divide(goal.getLimitAmount(), 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .doubleValue();

        log.info("Budget check: userId={} category={} spent={} limit={} percentage={}%",
                event.getUserId(), goal.getCategory(), totalSpent,
                goal.getLimitAmount(), Math.round(percentage * 100.0) / 100.0);

        // 6. Publish breach event if threshold crossed
        if (percentage >= 100) {
            log.warn("BUDGET EXCEEDED: userId={} category={} percentage={}%",
                    event.getUserId(), goal.getCategory(), percentage);
            budgetBreachPublisher.publish(event, goal.getLimitAmount(),
                    totalSpent, percentage, AlertType.BUDGET_EXCEEDED,goalUpdated);

        } else if (percentage >= goal.getWarningThreshold()) {
            log.warn("BUDGET WARNING: userId={} category={} percentage={}%",
                    event.getUserId(), goal.getCategory(), percentage);
            budgetBreachPublisher.publish(event, goal.getLimitAmount(),
                    totalSpent, percentage, AlertType.BUDGET_WARNING,goalUpdated);
        }
    }
}