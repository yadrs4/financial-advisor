package com.financialadvisor.transaction.service;

import com.financialadvisor.transaction.client.BudgetServiceClient;
import com.financialadvisor.transaction.exception.TransactionConflictException;
import com.financialadvisor.transaction.exception.TransactionNotFoundException;
import com.financialadvisor.transaction.messaging.CategorizationQueuePublisher;
import com.financialadvisor.transaction.model.entity.Transaction;
import com.financialadvisor.transaction.model.enums.Category;
import com.financialadvisor.transaction.model.enums.CategorizationStatus;
import com.financialadvisor.transaction.model.enums.TransactionSource;
import com.financialadvisor.transaction.model.enums.TransactionType;
import com.financialadvisor.transaction.model.request.TransactionRequest;
import com.financialadvisor.transaction.model.response.*;
import com.financialadvisor.transaction.repository.TransactionRepository;
import com.financialadvisor.transaction.websocket.CategoryUpdateWebSocketHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransactionService {

    private final TransactionRepository transactionRepository;
    private final BudgetServiceClient budgetServiceClient;
    private final CategorizationQueuePublisher categorizationQueuePublisher;
    private final CategoryUpdateWebSocketHandler categoryUpdateWebSocketHandler;

    // ─────────────────────────────────────────────────────────────────
    // CREATE
    // ─────────────────────────────────────────────────────────────────

    @Transactional
    public Mono<TransactionResponse> createTransaction(TransactionRequest request, UUID userId) {
        return createTransaction(request, userId, TransactionSource.MANUAL);
    }

    /**
     * Phase 1: Save transaction immediately with PENDING category.
     * Phase 2: Publish to categorization-queue for AI processing.

     * The two phases are chained reactively — Phase 2 only runs
     * after Phase 1 completes successfully.
     */
    @Transactional
    public Mono<TransactionResponse> createTransaction(TransactionRequest request,
                                                       UUID userId,
                                                       TransactionSource source) {
        Transaction transaction = Transaction.builder()
                .userId(userId)
                .description(request.getDescription())
                .amount(request.getAmount())
                .type(request.getType().name())
                .category(Category.PENDING.name())
                .categorizationStatus(CategorizationStatus.PENDING.name())
                .date(request.getDate())
                .notes(request.getNotes())
                .build();

        return transactionRepository.save(transaction)
                .flatMap(saved -> {
                    log.info("Transaction saved: id={}, userId={}, source={}",
                            saved.getId(), userId, source);

                    CategorizationEvent event = CategorizationEvent.builder()
                            .transactionId(saved.getId())
                            .userId(saved.getUserId())
                            .description(saved.getDescription())
                            .amount(saved.getAmount())
                            .type(saved.getType())
                            .date(saved.getDate())
                            .source(source)
                            .build();

                    // Publish to SQS — non-blocking, chained on save
                    return categorizationQueuePublisher.publish(event)
                            .thenReturn(saved);
                })
                .map(this::toResponse)
                .doOnError(error ->
                        log.error("Failed to create transaction: userId={}, error={}", userId, error.getMessage())
                );
    }

    // ─────────────────────────────────────────────────────────────────
    // READ
    // ─────────────────────────────────────────────────────────────────

    public Mono<PagedResponse<TransactionResponse>> getTransactions(UUID userId,
                                                                    int page,
                                                                    int size,
                                                                    String type,
                                                                    String category,
                                                                    LocalDate startDate,
                                                                    LocalDate endDate) {
        PageRequest pageable = PageRequest.of(page, size,
                Sort.by(Sort.Direction.DESC, "date"));

        Flux<Transaction> transactions;
        Mono<Long> count;

        if (type != null) {
            transactions = transactionRepository
                    .findByUserIdAndType(userId, type.toUpperCase(), pageable);
            count = transactionRepository.countByUserIdAndType(userId, type.toUpperCase());
        } else if (category != null) {
            transactions = transactionRepository
                    .findByUserIdAndCategory(userId, category.toUpperCase(), pageable);
            count = transactionRepository.countByUserIdAndCategory(userId, category.toUpperCase());
        } else if (startDate != null && endDate != null) {
            transactions = transactionRepository
                    .findByUserIdAndDateBetween(userId, startDate, endDate, pageable);
            count = transactionRepository.countByUserIdAndDateBetween(userId, startDate, endDate);
        } else {
            transactions = transactionRepository.findByUserId(userId, pageable);
            count = transactionRepository.countByUserId(userId);
        }

        return Mono.zip(
                transactions.map(this::toResponse).collectList(),
                count
        ).map(tuple -> {
            List<TransactionResponse> content = tuple.getT1();
            long total = tuple.getT2();
            int totalPages = (int) Math.ceil((double) total / size);

            return PagedResponse.<TransactionResponse>builder()
                    .content(content)
                    .page(page)
                    .size(size)
                    .totalElements(total)
                    .totalPages(totalPages)
                    .last(page >= totalPages - 1)
                    .build();
        });
    }

    public Mono<TransactionResponse> getTransactionById(UUID id, UUID userId) {
        return transactionRepository.findByIdAndUserId(id, userId)
                .map(this::toResponse)
                .switchIfEmpty(Mono.error(
                        new TransactionNotFoundException("Transaction not found: " + id)
                ));
    }

    // ─────────────────────────────────────────────────────────────────
    // UPDATE
    // ─────────────────────────────────────────────────────────────────

    @Transactional
    public Mono<TransactionResponse> updateTransaction(UUID id,
                                                       UUID userId,
                                                       TransactionRequest request) {
        return transactionRepository.findByIdAndUserId(id, userId)
                .switchIfEmpty(Mono.error(
                        new TransactionNotFoundException("Transaction not found: " + id)
                ))
                .flatMap(existing -> {
                    boolean descriptionChanged = !existing.getDescription()
                            .equals(request.getDescription());

                    if (descriptionChanged) {
                        existing.setCategory(Category.PENDING.name());
                        existing.setCategorizationStatus(CategorizationStatus.PENDING.name());
                    }

                    existing.setDescription(request.getDescription());
                    existing.setAmount(request.getAmount());
                    existing.setType(request.getType().name());
                    existing.setDate(request.getDate());
                    existing.setNotes(request.getNotes());

                    return transactionRepository.save(existing)
                            .flatMap(saved -> {
                                if (descriptionChanged) {
                                    CategorizationEvent event = CategorizationEvent.builder()
                                            .transactionId(saved.getId())
                                            .userId(saved.getUserId())
                                            .description(saved.getDescription())
                                            .amount(saved.getAmount())
                                            .type(saved.getType())
                                            .date(saved.getDate())
                                            .source(TransactionSource.MANUAL)
                                            .build();
                                    return categorizationQueuePublisher.publish(event).thenReturn(saved);
                                } else {
                                    // Description unchanged — no re-categorization, so budget-service
                                    // would otherwise never learn amount/type/date changed at all.
                                    return budgetServiceClient
                                            .updateSpend(saved.getId(), saved.getUserId(), saved.getType(), saved.getDate(), saved.getAmount())
                                            .thenReturn(saved);
                                }
                            });
                })
                .onErrorMap(OptimisticLockingFailureException.class,
                        ex -> new TransactionConflictException(
                                "This transaction was updated elsewhere (likely categorization completing) — refresh and try again."))
                .map(this::toResponse);
    }

    // ─────────────────────────────────────────────────────────────────
    // DELETE
    // ─────────────────────────────────────────────────────────────────

    @Transactional
    public Mono<Void> deleteTransactionRecord(UUID id, UUID userId) {
        return transactionRepository.findByIdAndUserId(id, userId)
                .switchIfEmpty(Mono.error(
                        new TransactionNotFoundException("Transaction not found: " + id)
                ))
                .flatMap(transactionRepository::delete)
                // delete() is also @Version-protected automatically — if
                // categorization's write-back lands between this read and
                // the delete, this throws instead of silently deleting a
                // row that was just updated with data the caller never saw.
                .onErrorMap(OptimisticLockingFailureException.class,
                        ex -> new TransactionConflictException(
                                "This transaction was updated elsewhere — refresh and try again."))
                .doOnSuccess(v -> log.info("Transaction deleted: id={}, userId={}", id, userId));
    }

    // ─────────────────────────────────────────────────────────────────
    // SUMMARY — used by Dashboard chart
    // ─────────────────────────────────────────────────────────────────

    public Mono<CategorySummaryResponse> getMonthlySummary(UUID userId) {
        String currentMonth = YearMonth.now()
                .format(DateTimeFormatter.ofPattern("yyyy-MM"));

        return Mono.zip(
                transactionRepository.getCategoryBreakdownCurrentMonth(userId).collectList(),
                transactionRepository.getTotalExpensesCurrentMonth(userId),
                transactionRepository.getTotalIncomeCurrentMonth(userId)
        ).map(tuple -> {
            var breakdown = tuple.getT1();
            BigDecimal totalExpenses = tuple.getT2();
            BigDecimal totalIncome   = tuple.getT3();

            List<CategorySummaryResponse.CategoryBreakdown> breakdownList = breakdown.stream()
                    .map(row -> {
                        double percentage = totalExpenses.compareTo(BigDecimal.ZERO) > 0
                                ? row.getAmount()
                                .divide(totalExpenses, 4, RoundingMode.HALF_UP)
                                .multiply(BigDecimal.valueOf(100))
                                .doubleValue()
                                : 0.0;

                        return CategorySummaryResponse.CategoryBreakdown.builder()
                                .category(row.getCategory())
                                .amount(row.getAmount())
                                .count(row.getCount())
                                .percentage(Math.round(percentage * 10.0) / 10.0)
                                .build();
                    })
                    .toList();

            return CategorySummaryResponse.builder()
                    .month(currentMonth)
                    .totalExpenses(totalExpenses)
                    .totalIncome(totalIncome)
                    .breakdown(breakdownList)
                    .build();
        });
    }

    // ─────────────────────────────────────────────────────────────────
    // CSV IMPORT
    // ─────────────────────────────────────────────────────────────────

    /**
     * Bulk import transactions from CSV.
     * Each row is saved and published to categorization-queue individually.

     * CSV format: description,amount,type,date,notes
     * Example:    "Chipotle",12.50,EXPENSE,2026-06-01,dining
     */
    public Mono<CsvImportResponse> importFromCsv(String csvContent, UUID userId) {
        List<CsvImportResponse.SkippedRow> skipped = new CopyOnWriteArrayList<>();

        return Flux.fromArray(csvContent.split("\n"))
                .skip(1)
                .filter(line -> !line.isBlank())
                .flatMap(line -> Mono.fromCallable(() -> parseCsvRow(line))
                        .flatMap(request -> createTransaction(request, userId, TransactionSource.CSV_IMPORT))
                        .onErrorResume(ex -> {
                            log.warn("Skipping invalid CSV row for userId={}: {}", userId, ex.getMessage());
                            skipped.add(CsvImportResponse.SkippedRow.builder()
                                    .rawLine(line)
                                    .reason(ex.getMessage())
                                    .build());
                            return Mono.empty();
                        }))
                .collectList()
                .map(imported -> CsvImportResponse.builder()
                        .imported(imported)
                        .skipped(skipped)
                        .build())
                .doOnSuccess(result -> {
                    assert result != null;
                    log.info("CSV import complete for userId={}: {} imported, {} skipped",
                            userId, result.getImported().size(), result.getSkipped().size());
                });
    }

    private TransactionRequest parseCsvRow(String row) {
        String[] columns = row.split(",", -1);
        if (columns.length < 4) {
            throw new IllegalArgumentException("Invalid CSV row: " + row);
        }

        LocalDate date = LocalDate.parse(columns[3].trim());
        if (date.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException(
                    "Invalid CSV row (date cannot be in the future): " + row);
        }

        return TransactionRequest.builder()
                .description(columns[0].trim().replace("\"", ""))
                .amount(new BigDecimal(columns[1].trim()))
                .type(TransactionType.valueOf(columns[2].trim().toUpperCase()))
                .date(LocalDate.parse(columns[3].trim()))
                .notes(columns.length > 4 ? columns[4].trim() : null)
                .build();
    }

    /**
     * Updates category after AI categorization completes.
     * Called by TransactionController's internal endpoint,
     * which is invoked by categorization-service.
     * Also pushes WebSocket update to the user's browser.
     *
     * Fetch-then-save() rather than a raw @Modifying @Query — this is
     * what actually gets Spring Data's automatic @Version-based
     * optimistic locking, since that mechanism only wraps generated
     * save()/delete() calls, not hand-written queries. Costs one extra
     * round-trip versus a targeted UPDATE, which is negligible here
     * given this write only ever follows a Claude call already
     * measured at 20-25s in production — the round-trip is noise by
     * comparison, and correctness-by-construction (impossible to
     * forget the version check) is worth more than the saved
     * millisecond given how infrequently and how late in the pipeline
     * this runs.
     */
    @Transactional
    public Mono<Void> updateCategoryFromInternal(UUID transactionId,
                                                 UUID userId,
                                                 String category) {
        return transactionRepository.findByIdAndUserId(transactionId, userId)
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("Category update matched no rows: transactionId={}", transactionId);
                    return Mono.empty();
                }))
                .flatMap(existing -> {
                    existing.setCategory(category);
                    existing.setCategorizationStatus(CategorizationStatus.COMPLETED.name());
                    return transactionRepository.save(existing);
                })
                .doOnNext(saved -> {
                    log.info("Category updated: transactionId={}", transactionId);
                    categoryUpdateWebSocketHandler.pushCategoryUpdate(
                            userId.toString(), transactionId, category);
                })
                .then();
    }

    /*Called by insight-service to fetch recent transactions for a user within this month.*/
    public Flux<InternalTransactionResponse> getTransactionsForUserBetween(
            UUID userId, LocalDate startDate, LocalDate endDate) {

        return transactionRepository.findByUserIdAndDateBetweenAndType(
                        userId, startDate, endDate, "EXPENSE")
                .map(tx -> InternalTransactionResponse.builder()
                        .id(tx.getId())
                        .userId(tx.getUserId())
                        .description(tx.getDescription())
                        .amount(tx.getAmount())
                        .type(tx.getType())
                        .category(tx.getCategory())
                        .categorizationStatus(tx.getCategorizationStatus())
                        .date(tx.getDate())
                        .build());
    }

    // ─────────────────────────────────────────────────────────────────
    // MAPPER
    // ─────────────────────────────────────────────────────────────────

    private TransactionResponse toResponse(Transaction t) {
        return TransactionResponse.builder()
                .id(t.getId())
                .description(t.getDescription())
                .amount(t.getAmount())
                .type(t.getType())
                .category(t.getCategory())
                .categorizationStatus(t.getCategorizationStatus())
                .date(t.getDate())
                .notes(t.getNotes())
                .createdAt(t.getCreatedAt())
                .updatedAt(t.getUpdatedAt())
                .build();
    }

    public Mono<Void> deleteTransactionsBefore(UUID userId, LocalDate cutoff) {
        return transactionRepository.deleteAllByUserIdAndDateBefore(userId, cutoff)
                .then(budgetServiceClient.bulkPurgeSpendData(userId, cutoff))
                .doOnSuccess(v -> log.info("Purged transactions before {} for userId={}", cutoff, userId));
    }
}