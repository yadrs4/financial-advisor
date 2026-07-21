package com.financialadvisor.transaction.schedulers;

import com.financialadvisor.transaction.model.entity.PlaidItem;
import com.financialadvisor.transaction.repository.PlaidItemRepository;
import com.financialadvisor.transaction.service.TransactionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * Retention purge for Plaid-linked (PREMIUM_USER) accounts — purge only,
 * no reseed. Unlike DemoDataSeedingJob's synthetic demo accounts, a
 * premium account's "new data" comes from PlaidSyncJob's ongoing sync,
 * not from anything this app fabricates — so there's nothing to
 * regenerate here, only old data to age out.

 * Same 2-month rolling retention window as the demo accounts (keep
 * current + prior month), for consistency, and it reuses
 * TransactionService.deleteTransactionsBefore exactly as-is.
 */

@Slf4j
@Service
@RequiredArgsConstructor
public class PlaidDataRetentionJob {

    private final PlaidItemRepository plaidItemRepository;
    private final TransactionService transactionService;

    private static final int RETENTION_MONTHS = 2;

    @Scheduled(cron = "0 0 1 1 * *") // 1:00 AM on the 1st — same day as demo purge, offset 30 min later
    public void purgeOldPlaidData() {
        LocalDate cutoff = YearMonth.now().minusMonths(RETENTION_MONTHS - 1).atDay(1);
        log.info("Purging Plaid-linked account transactions before {}", cutoff);

        Flux.from(plaidItemRepository.findAll())
                .map(PlaidItem::getUserId)
                .distinct() // defensive — plaid_items.user_id is already UNIQUE, but cheap to guard
                .flatMap(userId -> transactionService.deleteTransactionsBefore(userId, cutoff))
                .doOnComplete(() -> log.info("Plaid-linked retention purge complete, cutoff={}", cutoff))
                .subscribe();
    }
}