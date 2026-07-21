package com.financialadvisor.transaction.schedulers;

import com.financialadvisor.transaction.model.enums.PlaidLinkStatus;
import com.financialadvisor.transaction.model.enums.TransactionSource;
import com.financialadvisor.transaction.repository.PlaidItemRepository;
import com.financialadvisor.transaction.service.PlaidService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlaidSyncJob {

    private final PlaidItemRepository plaidItemRepository;
    private final PlaidService plaidService;

    /**
     * Initial sync happens immediately when a user connects via
     * PlaidService.exchangeAndStore — this scheduled sweep only needs to
     * catch ongoing updates afterward.

     * Every 2 days rather than more frequently. Note the
     * day-of-month field's `* /2` semantics: this fires on days 1, 3, 5, 7...
     * of the calendar month, resetting at each month boundary — not a
     * strict rolling 48-hour interval.

     * In real-world use Plaid Webhooks to get
     * informed about the new data availability and trigger this job.
     *
     */
    @Scheduled(cron = "0 0 6 */2 * *") // every 2 days at 6:00 AM //@Scheduled(cron = "0 */2 * * * *")
    public void syncAllPlaidItems() {
        Flux.from(plaidItemRepository.findByStatus(PlaidLinkStatus.ACTIVE.name()))
                .flatMap(item -> plaidService.syncTransactions(item, TransactionSource.PLAID_SYNC))
                .doOnComplete(() -> log.info("Plaid sync sweep complete"))
                .subscribe();
    }
}