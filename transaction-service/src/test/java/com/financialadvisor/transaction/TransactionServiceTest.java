package com.financialadvisor.transaction;

import com.financialadvisor.transaction.messaging.CategorizationQueuePublisher;
import com.financialadvisor.transaction.model.entity.Transaction;
import com.financialadvisor.transaction.model.enums.Category;
import com.financialadvisor.transaction.model.enums.CategorizationStatus;
import com.financialadvisor.transaction.model.enums.TransactionType;
import com.financialadvisor.transaction.model.request.TransactionRequest;
import com.financialadvisor.transaction.repository.TransactionRepository;
import com.financialadvisor.transaction.service.TransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("TransactionService Tests")
class TransactionServiceTest {

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private CategorizationQueuePublisher categorizationQueuePublisher;

    @InjectMocks
    private TransactionService transactionService;

    private UUID userId;
    private UUID transactionId;
    private TransactionRequest validRequest;
    private Transaction savedTransaction;

    @BeforeEach
    void setUp() {
        userId        = UUID.randomUUID();
        transactionId = UUID.randomUUID();

        validRequest = TransactionRequest.builder()
            .description("Chipotle")
            .amount(new BigDecimal("12.50"))
            .type(TransactionType.EXPENSE)
            .date(LocalDate.now())
            .build();

        savedTransaction = Transaction.builder()
            .id(transactionId)
            .userId(userId)
            .description("Chipotle")
            .amount(new BigDecimal("12.50"))
            .type("EXPENSE")
            .category(Category.PENDING.name())
            .categorizationStatus(CategorizationStatus.PENDING.name())
            .date(LocalDate.now())
            .createdAt(LocalDateTime.now())
            .updatedAt(LocalDateTime.now())
            .build();
    }

    @Test
    @DisplayName("createTransaction saves with PENDING category and publishes to SQS")
    void createTransaction_savesPendingAndPublishes() {
        when(transactionRepository.save(any(Transaction.class)))
            .thenReturn(Mono.just(savedTransaction));
        when(categorizationQueuePublisher.publish(any()))
            .thenReturn(Mono.empty());

        StepVerifier.create(transactionService.createTransaction(validRequest, userId))
            .assertNext(response -> {
                assertThat(response.getId()).isEqualTo(transactionId);
                assertThat(response.getDescription()).isEqualTo("Chipotle");
                assertThat(response.getAmount()).isEqualByComparingTo("12.50");
                assertThat(response.getCategory()).isEqualTo("PENDING");
                assertThat(response.getCategorizationStatus()).isEqualTo("PENDING");
            })
            .verifyComplete();

        // Verify SQS was published with correct data
        verify(categorizationQueuePublisher).publish(
            argThat(event ->
                event.getTransactionId().equals(transactionId) &&
                event.getUserId().equals(userId) &&
                event.getDescription().equals("Chipotle")
            )
        );
    }

    @Test
    @DisplayName("createTransaction returns error when repository fails")
    void createTransaction_repositoryFailure_returnsError() {
        when(transactionRepository.save(any(Transaction.class)))
            .thenReturn(Mono.error(new RuntimeException("DB connection failed")));

        StepVerifier.create(transactionService.createTransaction(validRequest, userId))
            .expectErrorMatches(error ->
                error instanceof RuntimeException &&
                error.getMessage().equals("DB connection failed")
            )
            .verify();
    }

    @Test
    @DisplayName("getTransactionById returns not found error for wrong userId")
    void getTransactionById_wrongUser_returnsNotFound() {
        UUID wrongUserId = UUID.randomUUID();

        when(transactionRepository.findByIdAndUserId(transactionId, wrongUserId))
            .thenReturn(Mono.empty());

        StepVerifier.create(
            transactionService.getTransactionById(transactionId, wrongUserId))
            .expectErrorMatches(error ->
                error.getMessage().contains("Transaction not found")
            )
            .verify();
    }

    // Helper for argument matching
    private <T> T argThat(java.util.function.Predicate<T> predicate) {
        return org.mockito.ArgumentMatchers.argThat(predicate::test);
    }
}
