package com.financialadvisor.transaction.repository;

import com.financialadvisor.transaction.model.entity.PlaidItem;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Repository
public interface PlaidItemRepository extends ReactiveCrudRepository<PlaidItem, UUID> {
    Mono<PlaidItem> findByUserId(UUID userId);
    Flux<PlaidItem> findByStatus(String status);

}