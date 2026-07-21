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
@Table("plaid_items")
public class PlaidItem {

    @Id
    private UUID id;

    @Column("user_id")
    private UUID userId;

    @Column("access_token")
    private String accessToken;

    @Column("item_id")
    private String itemId;

    @Column("status")
    private String status; // ACTIVE | PAUSED | NEEDS_REPAIR — see PlaidLinkStatus

    @Column("sync_cursor")
    private String syncCursor;

    @Column("created_at")
    private LocalDateTime createdAt;

    @Column("updated_at")
    private LocalDateTime updatedAt;
}