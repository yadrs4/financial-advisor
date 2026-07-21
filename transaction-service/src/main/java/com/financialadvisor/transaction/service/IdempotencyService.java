package com.financialadvisor.transaction.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.financialadvisor.transaction.exception.IdempotencyKeyReuseException;
import com.financialadvisor.transaction.exception.IdempotentRequestInProgressException;
import com.financialadvisor.transaction.model.entity.IdempotencyKey;
import com.financialadvisor.transaction.repository.IdempotencyKeyRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Stripe-style idempotency: a client-generated key, stable across retries
 * of the SAME logical attempt, guarantees a request is only ever actually
 * processed once — a retried/duplicated request returns the original
 * cached response instead of creating a second row.

 * Concurrency safety comes from the database's own unique constraint on
 * (user_id, idempotency_key), not application-level locking — two
 * simultaneous requests with the same key race to INSERT a PENDING row;
 * exactly one wins, the other gets a constraint violation and is told
 * the request is already in progress.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final ObjectMapper objectMapper;

    public <T> Mono<ResponseEntity<T>> execute(
            UUID userId,
            String idempotencyKey,
            Object requestBody,
            Class<T> responseType,
            Supplier<Mono<T>> operation,
            HttpStatus successStatus) {

        String requestHash = hash(requestBody);

        return repository.findByUserIdAndIdempotencyKey(userId, idempotencyKey)
                .flatMap(existing -> handleExisting(existing, requestHash, responseType))
                .switchIfEmpty(insertPendingAndExecute(userId, idempotencyKey, requestHash, operation, successStatus));
    }

    private <T> Mono<ResponseEntity<T>> handleExisting(
            IdempotencyKey existing, String requestHash, Class<T> responseType) {

        if (!existing.getRequestHash().equals(requestHash)) {
            return Mono.error(new IdempotencyKeyReuseException(
                    "Idempotency-Key was already used with a different request body"));
        }

        if ("PENDING".equals(existing.getStatus())) {
            return Mono.error(new IdempotentRequestInProgressException(
                    "A request with this Idempotency-Key is already being processed"));
        }

        // COMPLETED — replay the original response instead of reprocessing
        try {
            T cached = objectMapper.readValue(existing.getResponseBody(), responseType);
            log.info("Idempotent replay: userId={}, key={}", existing.getUserId(), existing.getIdempotencyKey());
            return Mono.just(ResponseEntity.status(existing.getResponseStatusCode()).body(cached));
        } catch (Exception e) {
            return Mono.error(new IllegalStateException("Failed to deserialize cached idempotent response", e));
        }
    }

    private <T> Mono<ResponseEntity<T>> insertPendingAndExecute(
            UUID userId, String idempotencyKey, String requestHash,
            Supplier<Mono<T>> operation, HttpStatus successStatus) {

        IdempotencyKey pending = IdempotencyKey.builder()
                .userId(userId)
                .idempotencyKey(idempotencyKey)
                .requestHash(requestHash)
                .status("PENDING")
                .createdAt(LocalDateTime.now())
                .build();

        return repository.save(pending)
                .onErrorMap(DuplicateKeyException.class, e -> new IdempotentRequestInProgressException(
                        "A request with this Idempotency-Key is already being processed"))
                .then(Mono.defer(operation))
                .flatMap(result -> {
                    String body = serialize(result);
                    return repository.markCompleted(userId, idempotencyKey, successStatus.value(), body)
                            .thenReturn(ResponseEntity.status(successStatus).body(result));
                });
    }

    private String hash(Object requestBody) {
        try {
            String json = objectMapper.writeValueAsString(requestBody);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(json.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : hashBytes) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to hash request body", e);
        }
    }

    private String serialize(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize response for idempotency cache", e);
        }
    }

    /**
     * Lightweight variant for internal (non-HTTP) callers — Plaid sync, CSV
     * import row-level dedup within a batch, etc. No response to cache or
     * replay; this just answers "has this exact key been processed before."
     * Returns Mono<true> if this call claimed it (proceed), false if it was
     * already claimed (skip — already imported).
     */
    public Mono<Boolean> tryClaim(UUID userId, String idempotencyKey) {
        IdempotencyKey claim = IdempotencyKey.builder()
                .userId(userId)
                .idempotencyKey(idempotencyKey)
                .status("COMPLETED")
                .createdAt(LocalDateTime.now())
                .build();

        return repository.save(claim)
                .thenReturn(true)
                .onErrorResume(DuplicateKeyException.class, e -> {
                    log.info("Skipping already-processed idempotency key: userId={}, key={}", userId, idempotencyKey);
                    return Mono.just(false);
                });
    }
}