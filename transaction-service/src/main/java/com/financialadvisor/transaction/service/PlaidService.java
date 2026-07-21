package com.financialadvisor.transaction.service;

import com.financialadvisor.transaction.exception.PlaidSyncException;
import com.financialadvisor.transaction.model.enums.TransactionSource;
import com.financialadvisor.transaction.model.response.PlaidErrorResponse;
import com.financialadvisor.transaction.model.entity.PlaidItem;
import com.financialadvisor.transaction.model.enums.PlaidLinkStatus;
import com.financialadvisor.transaction.model.enums.TransactionType;
import com.financialadvisor.transaction.model.request.TransactionRequest;
import com.financialadvisor.transaction.repository.PlaidItemRepository;
import com.financialadvisor.transaction.security.TokenCipherService;
import com.plaid.client.model.*;
import com.plaid.client.request.PlaidApi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.retry.Retry;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Plaid Sandbox integration — PREMIUM_USER only (enforced at the gateway via
 * UserPermissionFilter, and independently by requiring a plaid_items row
 * to exist before syncTransactions runs at all).

 * Plaid's Java client (retrofit-based) is blocking under the hood.
 * transaction-service is WebFlux — every call is wrapped in
 * Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic()) so a
 * blocking Plaid HTTP call never runs on a reactor-http-nio event loop
 * thread, same reasoning applied earlier in this project to any
 * synchronous SDK call inside a reactive service.

 * plaid_items.status — three
 * mutually-exclusive states (ACTIVE / PAUSED / NEEDS_REPAIR).
 * NEEDS_REPAIR is set only when Plaid's own error
 * response says the Item itself is broken (error_type=ITEM_ERROR) —
 * transient errors (e.g. TRANSACTIONS_SYNC_MUTATION_DURING_PAGINATION,
 * a Sandbox pagination race specific to the user_transactions_dynamic
 * persona) are retried with backoff and, if still unresolved, silently
 * deferred to the next scheduled sync rather than flagged as broken.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlaidService {

    private static final String TRANSIENT_ERROR_CODE = "TRANSACTIONS_SYNC_MUTATION_DURING_PAGINATION";
    private static final String ITEM_ERROR_TYPE = "ITEM_ERROR";

    private final PlaidApi plaidApi;
    private final PlaidItemRepository plaidItemRepository;
    private final TransactionService transactionService;
    private final IdempotencyService idempotencyService;
    private final TokenCipherService cipherService;
    private final JsonMapper jsonMapper;

    public Mono<String> createLinkToken(UUID userId) {
        LinkTokenTransactions transactionsOptions =
                new LinkTokenTransactions().daysRequested(30);

        return Mono.fromCallable(() -> {
            LinkTokenCreateRequest request = new LinkTokenCreateRequest()
                    .clientName("AI-Powered Financial Advisor")
                    .user(new LinkTokenCreateRequestUser().clientUserId(userId.toString()))
                    .products(List.of(Products.TRANSACTIONS))
                    .countryCodes(List.of(CountryCode.US))
                    .language("en")
                    .transactions(transactionsOptions);

            LinkTokenCreateResponse response = plaidApi.linkTokenCreate(request).execute().body();
            if (response == null) {
                throw new IllegalStateException("Plaid returned an empty link token response");
            }
            return response.getLinkToken();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * Update Mode — repairs a genuinely broken Item (expired credentials,
     * revoked consent) by passing the EXISTING access_token into
     * link_token/create, rather than starting a fresh Link session.
     * Per Plaid's own docs: "You do not need to repeat the
     * /item/public_token/exchange process when a user uses Link in
     * update mode" — same Item, same cursor, same history. Zero
     * duplication risk, unlike a fresh Connect after a hard disconnect.
     */
    public Mono<String> createUpdateModeLinkToken(UUID userId) {
        return plaidItemRepository.findByUserId(userId)
                .switchIfEmpty(Mono.error(new IllegalStateException("No linked Plaid item to repair")))
                .flatMap(item -> Mono.fromCallable(() -> {
                            String realAccessToken = cipherService.decrypt(item.getAccessToken());

                            LinkTokenCreateRequest request = new LinkTokenCreateRequest()
                                    .clientName("AI-Powered Financial Advisor")
                                    .user(new LinkTokenCreateRequestUser().clientUserId(userId.toString()))
                                    .products(List.of(Products.TRANSACTIONS))
                                    .countryCodes(List.of(CountryCode.US))
                                    .language("en")
                                    .accessToken(realAccessToken);

                            LinkTokenCreateResponse response = plaidApi.linkTokenCreate(request).execute().body();
                            if (response == null) {
                                throw new IllegalStateException("Plaid returned an empty update-mode link token response");
                            }
                            return response.getLinkToken();
                        })
                        .subscribeOn(Schedulers.boundedElastic()));
    }

    public Mono<PlaidLinkStatus> exchangeAndStore(UUID userId, String publicToken) {
        return plaidItemRepository.findByUserId(userId)
                .flatMap(existing -> {
                    log.info("Plaid item already linked for userId={}, itemId={} — skipping re-link",
                            userId, existing.getItemId());
                    return Mono.just(PlaidLinkStatus.valueOf(existing.getStatus()));
                })
                .switchIfEmpty(Mono.defer(() -> doExchangeAndStore(userId, publicToken)
                        .flatMap(item -> syncTransactions(item, TransactionSource.PLAID_SYNC_LIVE)
                                .onErrorResume(ex -> {
                                    log.warn("Immediate sync after link failed for userId={}, will retry on next " +
                                            "scheduled sweep: {}", userId, ex.getMessage());
                                    return Mono.empty();
                                })
                                .then(Mono.defer(() -> plaidItemRepository.findByUserId(userId)))
                                .map(refreshed -> PlaidLinkStatus.valueOf(refreshed.getStatus())))));
    }

    private Mono<PlaidItem> doExchangeAndStore(UUID userId, String publicToken) {
        return Mono.fromCallable(() -> {
                    ItemPublicTokenExchangeRequest request =
                            new ItemPublicTokenExchangeRequest().publicToken(publicToken);
                    ItemPublicTokenExchangeResponse response =
                            plaidApi.itemPublicTokenExchange(request).execute().body();

                    if (response == null) {
                        throw new IllegalStateException("Plaid token exchange returned no response");
                    }

                    LocalDateTime now = LocalDateTime.now();
                    return PlaidItem.builder()
                            .userId(userId)
                            .accessToken(cipherService.encrypt(response.getAccessToken()))
                            .itemId(response.getItemId())
                            .status(PlaidLinkStatus.ACTIVE.name())
                            .createdAt(now)
                            .updatedAt(now)
                            .build();
                })
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(plaidItemRepository::save)
                .doOnSuccess(item -> {
                    assert item != null;
                    log.info("Plaid item linked: userId={}, itemId={}", userId, item.getItemId());
                });
    }

    public Mono<Void> syncTransactions(PlaidItem item, TransactionSource source) {
        return syncOnce(item, source)
                .retryWhen(Retry
                        .backoff(3, Duration.ofMillis(500))
                        .maxBackoff(Duration.ofSeconds(3))
                        .filter(ex -> ex instanceof PlaidSyncException pse
                                && TRANSIENT_ERROR_CODE.equals(pse.getPlaidError().getError_code()))
                        .doBeforeRetry(signal -> log.info(
                                "Retrying Plaid sync after mutation-during-pagination for userId={}, attempt={}",
                                item.getUserId(), signal.totalRetries() + 1)))
                .onErrorResume(PlaidSyncException.class, ex -> {
                    if (ITEM_ERROR_TYPE.equals(ex.getPlaidError().getError_type())) {
                        log.warn("Plaid Item genuinely broken for userId={}: type={}, code={}",
                                item.getUserId(), ex.getPlaidError().getError_type(), ex.getPlaidError().getError_code());
                        return markNeedsRepair(item);
                    }
                    log.warn("Plaid sync failed non-terminally for userId={}, will retry on next scheduled sweep: " +
                            "type={}, code={}", item.getUserId(), ex.getPlaidError().getError_type(), ex.getPlaidError().getError_code());
                    return Mono.empty();
                })
                .onErrorResume(ex -> !(ex instanceof PlaidSyncException), ex -> {
                    // Non-Plaid failures (decrypt error, DB error, etc.) — log and
                    // defer to the next scheduled sweep rather than marking the
                    // Item broken based on something that wasn't actually Plaid's
                    // own assessment of the Item's health.
                    log.warn("Plaid sync failed with a non-Plaid error for userId={}: {}", item.getUserId(), ex.getMessage());
                    return Mono.empty();
                });
    }


    private Mono<Void> syncOnce(PlaidItem item, TransactionSource source) {
        return Mono.fromCallable(() -> {
                    String realAccessToken = cipherService.decrypt(item.getAccessToken());

                    TransactionsSyncRequest request = new TransactionsSyncRequest()
                            .accessToken(realAccessToken);

                    if (item.getSyncCursor() != null) {
                        request.cursor(item.getSyncCursor());
                    }

                    retrofit2.Response<TransactionsSyncResponse> raw =
                            plaidApi.transactionsSync(request).execute();

                    if (!raw.isSuccessful()) {
                        String errorBody = raw.errorBody() != null ? raw.errorBody().string() : "{}";
                        PlaidErrorResponse plaidError = jsonMapper.readValue(errorBody, PlaidErrorResponse.class);
                        log.warn("Plaid sync rejected: type={}, code={}",
                                plaidError.getError_type(), plaidError.getError_code());
                        throw new PlaidSyncException(plaidError);
                    }

                    TransactionsSyncResponse response = raw.body();
                    if (response == null) {
                        throw new IllegalStateException("Plaid sync returned no response");
                    }
                    return response;
                })
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(response ->
                        Flux.fromIterable(response.getAdded())
                                .flatMap(plaidTx -> {
                                    String key = "plaid:" + item.getItemId() + ":" + plaidTx.getTransactionId();
                                    return idempotencyService.tryClaim(item.getUserId(), key)
                                            .flatMap(claimed -> claimed
                                                    ? transactionService.createTransaction(
                                                    mapToTransactionRequest(plaidTx), item.getUserId(), source)
                                                    : Mono.empty())
                                            .onErrorResume(ex -> {
                                                log.warn("Skipping Plaid transaction during sync: userId={}, error={}",
                                                        item.getUserId(), ex.getMessage());
                                                return Mono.empty();
                                            });
                                })
                                .then(Mono.defer(() -> {
                                    item.setSyncCursor(response.getNextCursor());
                                    item.setUpdatedAt(LocalDateTime.now());
                                    return plaidItemRepository.save(item);
                                }))
                )
                .doOnSuccess(v -> log.info("Plaid sync complete for userId={}", item.getUserId()))
                .then();
    }

    private Mono<Void> markNeedsRepair(PlaidItem item) {
        item.setStatus(PlaidLinkStatus.NEEDS_REPAIR.name());
        item.setUpdatedAt(LocalDateTime.now());
        return plaidItemRepository.save(item).then();
    }

    /**
     * Deliberately ignores Plaid's own category classification — this
     * project's entire categorization story is "Claude AI categorizes it."
     * Every transaction, regardless of source (manual, CSV, Plaid), goes
     * through the same PENDING -> categorization-queue -> Claude path via
     * createTransaction. Feeding Plaid's category through here would
     * silently bypass that pipeline for Plaid-sourced transactions.
     */
    private TransactionRequest mapToTransactionRequest(Transaction plaidTx) {
        LocalDate date = plaidTx.getDate();

        TransactionType type = plaidTx.getAmount() > 0 ? TransactionType.EXPENSE : TransactionType.INCOME;
        BigDecimal amount = BigDecimal.valueOf(Math.abs(plaidTx.getAmount()));

        String description = plaidTx.getMerchantName() != null
                ? plaidTx.getMerchantName()
                : plaidTx.getName();

        return TransactionRequest.builder()
                .description(description)
                .amount(amount)
                .type(type)
                .date(date)
                .notes("Imported via Plaid (Sandbox)")
                .build();
    }

    public Mono<PlaidLinkStatus> getStatus(UUID userId) {
        return plaidItemRepository.findByUserId(userId)
                .map(item -> PlaidLinkStatus.valueOf(item.getStatus()))
                .defaultIfEmpty(PlaidLinkStatus.NOT_LINKED);
    }

    public Mono<PlaidLinkStatus> disconnect(UUID userId) {
        return plaidItemRepository.findByUserId(userId)
                .flatMap(item -> {
                    item.setStatus(PlaidLinkStatus.PAUSED.name());
                    item.setUpdatedAt(LocalDateTime.now());
                    return plaidItemRepository.save(item);
                })
                .map(item -> PlaidLinkStatus.valueOf(item.getStatus()));
    }

    public Mono<PlaidLinkStatus> reactivate(UUID userId) {
        return plaidItemRepository.findByUserId(userId)
                .flatMap(item -> {
                    item.setStatus(PlaidLinkStatus.ACTIVE.name());
                    item.setUpdatedAt(LocalDateTime.now());
                    return plaidItemRepository.save(item);
                })
                .flatMap(item -> syncTransactions(item, TransactionSource.PLAID_SYNC_LIVE)
                        .onErrorResume(ex -> {
                            log.warn("Immediate sync after reactivate failed for userId={}, will retry on next " +
                                    "scheduled sweep: {}", userId, ex.getMessage());
                            return Mono.empty();
                        })
                        .then(Mono.defer(() -> plaidItemRepository.findByUserId(userId)))
                        .map(refreshed -> PlaidLinkStatus.valueOf(refreshed.getStatus())));
    }
}