package com.financialadvisor.budget.client;

import com.financialadvisor.budget.model.dto.TransactionDetailDto;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/**
 * Used only by the reconciliation endpoint.
 */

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
     * Fetches all transactions for a user+month from transaction-service.
     * Used exclusively by reconciliation — not the normal budget-check path.
     * Blocks until the full list is received — acceptable in MVC/Tomcat context,
     * no reactor thread restriction here unlike transaction-service.
     */
    public List<TransactionDetailDto> getTransactionDetails(String userId, String month) {
        YearMonth yearMonth = YearMonth.parse(month);
        LocalDate startDate = yearMonth.atDay(1);
        LocalDate endDate = yearMonth.atEndOfMonth();

        log.info("Fetching transactions for reconciliation: userId={} month={}", userId, month);

        return webClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/internal/transactions")
                        .queryParam("userId", userId)
                        .queryParam("startDate", startDate)
                        .queryParam("endDate", endDate)
                        .build())
                .retrieve()
                .bodyToFlux(TransactionDetailDto.class)
                .collectList()
                .block();  // blocking is fine — MVC Tomcat thread, not a reactor thread
    }
}