package com.financialadvisor.categorization.client;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.UUID;

@Slf4j
@Component
public class TransactionServiceClient {

    @Value("${services.transaction.base-url}")
    private String baseUrl;

    @Value("${services.transaction.internal-secret}")
    private String internalSecret;

    private WebClient webClient;

    @PostConstruct
    public void init() {
        log.info("TransactionServiceClient base URL: {}", baseUrl);
        this.webClient = WebClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("X-Internal-Secret", internalSecret)
                .build();
    }

    /**
     * Calls transaction-service to flip category + categorization_status
     * from PENDING → the AI-assigned value.

     * Blocks until transaction-service responds — failure throws RuntimeException
     * which propagates to the SQS consumer, preventing message deletion
     * and triggering SQS retry → DLQ after maxReceiveCount.
     */
    public void updateCategory(UUID transactionId, UUID userId, String category) {
        try {
            webClient.put()
                    .uri(uriBuilder -> uriBuilder
                            .path("/internal/category-update")
                            .queryParam("transactionId", transactionId)
                            .queryParam("userId", userId)
                            .queryParam("category", category)
                            .build())
                    .retrieve()
                    .toBodilessEntity()
                    .block(); // block so failure propagates before message is deleted

            log.info("category-update ACK: userId={} transactionId={}", userId, transactionId);

        } catch (Exception e) {
            log.error("category-update FAILED: userId={} transactionId={} error={}", userId, transactionId, e.getMessage());
            throw new RuntimeException("Transaction service update failed", e); // rethrow
        }
    }
}