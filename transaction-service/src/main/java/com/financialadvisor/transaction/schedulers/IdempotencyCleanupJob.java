package com.financialadvisor.transaction.schedulers;

import com.financialadvisor.transaction.repository.IdempotencyKeyRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
public class IdempotencyCleanupJob {

    private final IdempotencyKeyRepository repository;

    // Matches Stripe's own documented idempotency window — a retried
    // request is only expected to be recognized as a duplicate within
    // 24h; beyond that, the record has done its job and can be purged.
    @Scheduled(cron = "0 30 3 * * *") // 3:30 AM daily
    public void purgeExpiredKeys() {
        repository.deleteOlderThan(LocalDateTime.now().minusHours(24))
                .doOnSuccess(v -> log.info("Idempotency key cleanup complete"))
                .subscribe();
    }
}