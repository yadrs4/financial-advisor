package com.financialadvisor.transaction.client;

import com.financialadvisor.transaction.model.request.BulkReversalRequest;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;

@Slf4j
@Component
public class BudgetServiceClient {

    @Value("${services.budget.base-url}")
    private String baseUrl;

    @Value("${services.budget.internal-secret}")
    private String internalSecret;

    private WebClient webClient;

    @PostConstruct
    public void init() {
        log.info("BudgetServiceClient base URL: {}", baseUrl);
        this.webClient = WebClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("X-Internal-Secret", internalSecret)
                .build();
    }

    /**
     * Reverses spend for a deleted transaction. Chained into the delete
     * pipeline by the caller (not fire-and-forget) so the HTTP response
     * waits for this to complete — without blocking a reactor thread.
     * On failure: logs and swallows rather than propagating.
     */
    public Mono<Void> removeSpend(UUID transactionId) {
        return webClient.delete()
                .uri("/api/budgets/internal/spend/{transactionId}", transactionId)
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofSeconds(3)) // don't let a hung budget-service hang delete
                .doOnSuccess(response -> log.info(
                        "Spend removal ACK from budget-service: transactionId={}", transactionId))
                .then()
                .onErrorResume(error -> {
                    log.error("Spend removal FAILED for transactionId={}: {}",
                            transactionId, error.getMessage());
                    return Mono.empty(); // swallow
                });
    }

    public Mono<Void> updateSpend(UUID transactionId, UUID userId, String type, LocalDate date, BigDecimal amount) {
        return webClient.put()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/budgets/internal/spend/{transactionId}")
                        .queryParam("userId", userId)
                        .queryParam("type", type)
                        .queryParam("date", date)
                        .queryParam("amount", amount)
                        .build(transactionId))
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofSeconds(3))
                .doOnSuccess(response -> log.info(
                        "Spend update ACK from budget-service: transactionId={}", transactionId))
                .then()
                .onErrorResume(error -> {
                    log.error("Spend update FAILED for transactionId={}: {}", transactionId, error.getMessage());
                    return Mono.empty(); // swallow — same resilience posture as removeSpend
                });
    }

    public Mono<Void> bulkPurgeSpendData(UUID userId, LocalDate cutoff) {
        return webClient.post()
                .uri("/api/budgets/internal/bulk-purge")
                .bodyValue(new BulkReversalRequest(userId.toString(), cutoff))
                .retrieve()
                .toBodilessEntity()
                .timeout(Duration.ofSeconds(5))
                .then()
                .onErrorResume(error -> {
                    log.error("Bulk spend purge FAILED for userId={}: {}", userId, error.getMessage());
                    return Mono.empty();
                });
    }
}