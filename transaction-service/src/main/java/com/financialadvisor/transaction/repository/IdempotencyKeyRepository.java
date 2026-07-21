package com.financialadvisor.transaction.repository;

import com.financialadvisor.transaction.model.entity.IdempotencyKey;
import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.UUID;

@Repository
public interface IdempotencyKeyRepository extends ReactiveCrudRepository<IdempotencyKey, UUID> {

    Mono<IdempotencyKey> findByUserIdAndIdempotencyKey(UUID userId, String idempotencyKey);

    @Modifying
    @Query("""
        UPDATE idempotency_keys
        SET status = 'COMPLETED', response_status_code = :statusCode, response_body = :responseBody
        WHERE user_id = :userId AND idempotency_key = :idempotencyKey
        """)
    Mono<Void> markCompleted(UUID userId, String idempotencyKey, int statusCode, String responseBody);


    @Modifying
    @Query("DELETE FROM idempotency_keys WHERE created_at < :cutoff")
    Mono<Void> deleteOlderThan(LocalDateTime cutoff);

}