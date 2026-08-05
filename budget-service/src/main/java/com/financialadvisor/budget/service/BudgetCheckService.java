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
import java.util.UUID;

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

        spendEventRepository.findById(event.getTransactionId())
                .ifPresentOrElse(
                        existing -> handleUpdate(event, category, existing),
                        () -> handleNewTransaction(event, category)
                );
    }

    /**
     * Original path — genuinely new transaction, never seen this
     * transactionId before.
     */
    private void handleNewTransaction(TransactionEvent event, Category category) {
        String transactionMonth = YearMonth.from(LocalDate.parse(event.getDate())).toString();

        // 1. Record this transaction as processed
        spendEventRepository.save(
                new SpendEvent(event.getTransactionId(), event.getUserId(), category,
                        transactionMonth, event.getAmount())
        );

        // 2. Upsert spend_summary — budget-service owns this data
        spendSummaryRepository.upsertSpend(
                event.getUserId(), category.name(), transactionMonth, event.getAmount());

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
        budgetGoalRepository.findByUserIdAndCategory(event.getUserId(), category)
                .ifPresentOrElse(
                        goal -> checkThresholdAndPublish(goal, transactionMonth, event, false),
                        () -> log.debug("No budget goal for userId={} category={} — spend tracked, no check needed",
                                event.getUserId(), category)
                );
    }



    private void handleUpdate(TransactionEvent event, Category newCategory, SpendEvent existing) {
        Category oldCategory = existing.getCategory();
        String oldMonth = existing.getMonth();
        BigDecimal oldAmount = existing.getAmount();
        String newMonth = YearMonth.from(LocalDate.parse(event.getDate())).toString();

        boolean unchanged = oldCategory.equals(newCategory)
                && oldMonth.equals(newMonth)
                && oldAmount.compareTo(event.getAmount()) == 0;

        if (unchanged) {
            log.debug("No effective spend change for transactionId={} — category/month/amount identical, skipping", event.getTransactionId());
            return;
        }

        log.info("Updating spend for transactionId={}: (edit, category changed)", event.getTransactionId());

        spendSummaryRepository.subtractSpend(event.getUserId(), oldCategory.name(), oldMonth, oldAmount);
        spendSummaryRepository.upsertSpend(event.getUserId(), newCategory.name(), newMonth, event.getAmount());

        // SpendEvent is an immutable ledger row (@Getter only, by design —
        // see its own class doc) — replaced, not mutated in place.
        spendEventRepository.deleteById(event.getTransactionId());
        spendEventRepository.save(
                new SpendEvent(event.getTransactionId(), event.getUserId(), newCategory, newMonth, event.getAmount())
        );

        insightTouchPublisher.publish(event.getUserId());

        String currentMonth = YearMonth.now().toString();
        if (newMonth.equals(currentMonth)) {
            budgetGoalRepository.findByUserIdAndCategory(event.getUserId(), newCategory)
                    .ifPresent(goal -> checkThresholdAndPublish(goal, newMonth, event, false));
        }
    }

    /**
     * Synchronous counterpart to handleUpdate — for edits where the
     * description didn't change (so no re-categorization fires, meaning
     * nothing would otherwise ever notify budget-service that the amount,
     * date, or type changed). Called directly by transaction-service's
     * BudgetServiceClient, not via the queue.
     *
     * Category is never passed in here — an edit with an unchanged
     * description never changes category, since category only ever changes
     * via re-categorization (handleUpdate's path).
     */
    @Transactional
    public void updateSpendForEdit(UUID transactionId, String userId,
                                   String newType, String newDate, BigDecimal newAmount) {

        var existingOpt = spendEventRepository.findById(transactionId);
        boolean newIsExpense = "EXPENSE".equalsIgnoreCase(newType);

        if (existingOpt.isEmpty()) {
            if (!newIsExpense) {
                // For INCOME etc.
                log.debug("No existing spend record and new type is not EXPENSE for transactionId={} — no-op", transactionId);
                return;
            }

            log.warn("Transaction {} had its type changed to EXPENSE outside the normal edit flow, with no " +
                    "category available — spend not recorded. The UI disables type changes during edit for " +
                    "exactly this reason; this path should only be reachable via a direct API call.", transactionId);
            return;
        }

        SpendEvent existing = existingOpt.get();
        Category category = existing.getCategory();
        String oldMonth = existing.getMonth();
        BigDecimal oldAmount = existing.getAmount();

        if (!newIsExpense) {
            // Same as above — the UI disables type changes during edit, so
            // this reversal path should be unreachable through the normal
            // app. Kept as defense-in-depth for a direct API call, not
            // something the frontend can actually trigger.
            log.info("Transaction {} had its type changed to INCOME outside the normal edit flow — ", transactionId);
            spendSummaryRepository.subtractSpend(userId, category.name(), oldMonth, oldAmount);
            spendEventRepository.deleteById(transactionId);
            insightTouchPublisher.publish(userId);
            return;
        }

        String newMonth = YearMonth.from(LocalDate.parse(newDate)).toString();
        boolean unchanged = oldMonth.equals(newMonth) && oldAmount.compareTo(newAmount) == 0;

        if (unchanged) {
            log.debug("No effective spend change for transactionId={} — amount/date identical, skipping", transactionId);
            return;
        }

        log.info("Updating spend for transactionId={} (edit, same category, amount or date changed)", transactionId);

        spendSummaryRepository.subtractSpend(userId, category.name(), oldMonth, oldAmount);
        spendSummaryRepository.upsertSpend(userId, category.name(), newMonth, newAmount);

        spendEventRepository.deleteById(transactionId);
        spendEventRepository.save(new SpendEvent(transactionId, userId, category, newMonth, newAmount));

        insightTouchPublisher.publish(userId);

        String currentMonth = YearMonth.now().toString();
        if (newMonth.equals(currentMonth)) {
            budgetGoalRepository.findByUserIdAndCategory(userId, category)
                    .ifPresent(goal -> {
                        TransactionEvent syntheticEvent = new TransactionEvent(
                                transactionId, userId, category.name(), newAmount, newType, newDate);
                        checkThresholdAndPublish(goal, newMonth, syntheticEvent, false);
                    });
        }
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