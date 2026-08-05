package com.financialadvisor.transaction.model.entity;

import com.financialadvisor.transaction.model.enums.Category;
import com.financialadvisor.transaction.model.enums.CategorizationStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("transactions")
public class Transaction {

    @Id
    private UUID id;

    @Column("user_id")
    private UUID userId;

    @Column("description")
    private String description;

    @Column("amount")
    private BigDecimal amount;

    @Column("type")
    private String type;                         // stored as VARCHAR — mapped from TransactionType

    @Column("category")
    @Builder.Default
    private String category = Category.PENDING.name();

    @Column("categorization_status")
    @Builder.Default
    private String categorizationStatus = CategorizationStatus.PENDING.name();

    @Column("date")
    private LocalDate date;

    @Column("notes")
    private String notes;

    @CreatedDate
    @Column("created_at")
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column("updated_at")
    private LocalDateTime updatedAt;

    // Enables Spring Data R2DBC's automatic optimistic locking on
    // save()/delete() — appends "AND version = ?" to the generated
    // UPDATE/DELETE and throws OptimisticLockingFailureException if the
    // row was modified since it was read.
    @Version
    @Column("version")
    private Long version;
}