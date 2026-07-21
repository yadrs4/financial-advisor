package com.financialadvisor.transaction.model.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("idempotency_keys")
public class IdempotencyKey {

    @Id
    private UUID id;

    @Column("user_id")
    private UUID userId;

    @Column("idempotency_key")
    private String idempotencyKey;

    @Column("request_hash")
    private String requestHash;

    @Column("status")
    private String status; // PENDING | COMPLETED

    @Column("response_status_code")
    private Integer responseStatusCode;

    @Column("response_body")
    private String responseBody;

    @Column("created_at")
    private LocalDateTime createdAt;
}