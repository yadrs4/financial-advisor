package com.financialadvisor.transaction.schedulers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.financialadvisor.transaction.messaging.CategorizationQueuePublisher;
import com.financialadvisor.transaction.model.entity.Transaction;
import com.financialadvisor.transaction.model.enums.CategorizationStatus;
import com.financialadvisor.transaction.model.enums.TransactionSource;
import com.financialadvisor.transaction.model.response.CategorizationEvent;
import com.financialadvisor.transaction.repository.TransactionRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;

import java.time.LocalDateTime;
import java.util.*;


@Slf4j
@Service
@RequiredArgsConstructor
public class PendingTransactionRecoveryJob {

    private final TransactionRepository transactionRepository;
    private final CategorizationQueuePublisher categorizationQueuePublisher;
    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper;


    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.categorization-dlq}")
    private String categorizationDlqName;

    private String categorizationDlqUrl;

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.categorizationDlqUrl = sqsEndpoint + "/000000000000/" + categorizationDlqName;
        } else {
            this.categorizationDlqUrl = sqsClient
                    .getQueueUrl(r -> r.queueName(categorizationDlqName))
                    .queueUrl();
        }
        log.info("Categorization DLQ URL: {}", categorizationDlqUrl);
    }

    @Scheduled(cron = "0 0 2 * * *") // every day at 2AM
    public void recoverStuckTransactions() {
        LocalDateTime threshold = LocalDateTime.now().minusHours(24);
        Set<UUID> republishedIds = new HashSet<>();

        transactionRepository
                .findByCategorizationStatusAndCreatedAtBefore(
                        CategorizationStatus.PENDING, threshold)
                .flatMap(transaction -> {
                    log.info("Recovering stuck transaction id={}", transaction.getId());
                    republishedIds.add(transaction.getId());
                    return categorizationQueuePublisher.publish(buildEvent(transaction));
                })
                .doOnComplete(() -> purgeStaleDlqMessages(republishedIds))
                .subscribe();
    }

    /**
     * Sweeps the DLQ only for transactions this job just republished —
     * not all COMPLETED transactions. A COMPLETED transaction in the DLQ
     * that was NOT republished by this run is a Scenario B failure
     * (budget-queue publish failed after successful categorization) and
     * still requires manual replay. Deleting those here would silently
     * discard a genuine unresolved failure.
     */
    private void purgeStaleDlqMessages(Set<UUID> republishedIds) {
        if (republishedIds.isEmpty()) {
            log.info("No transactions were republished — skipping DLQ sweep");
            return;
        }

        log.info("Sweeping categorization DLQ for {} republished transactions", republishedIds.size());
        int deleted = 0;

        while (true) {
            List<Message> messages = sqsClient.receiveMessage(
                    ReceiveMessageRequest.builder()
                            .queueUrl(categorizationDlqUrl)
                            .maxNumberOfMessages(10)
                            .waitTimeSeconds(0)
                            .build()
            ).messages();

            if (messages.isEmpty()) break;

            for (Message message : messages) {
                try {
                    CategorizationEvent payload = objectMapper
                            .readValue(message.body(), CategorizationEvent.class);

                    // Only delete if this transaction was republished by THIS run
                    // Scenario B DLQ messages (COMPLETED but not republished here)
                    // are left untouched — they need manual replay
                    if (!republishedIds.contains(payload.getTransactionId())) {
                        log.debug("Skipping DLQ message not republished by this run: transactionId={}",
                                payload.getTransactionId());
                        continue;
                    }

                    Transaction transaction = transactionRepository
                            .findById(payload.getTransactionId())
                            .block();

                    if (transaction == null ||
                            Objects.equals(transaction.getCategorizationStatus(), CategorizationStatus.COMPLETED.name())) {
                        sqsClient.deleteMessage(DeleteMessageRequest.builder()
                                .queueUrl(categorizationDlqUrl)
                                .receiptHandle(message.receiptHandle())
                                .build());
                        log.info("Deleted stale DLQ message for self-healed transactionId={}",
                                payload.getTransactionId());
                        deleted++;
                    } else {
                        log.info("DLQ message still unresolved (still PENDING): transactionId={}",
                                payload.getTransactionId());
                    }

                } catch (Exception e) {
                    log.error("Failed to inspect DLQ message {}: {}",
                            message.messageId(), e.getMessage());
                }
            }
        }

        log.info("DLQ sweep complete: {} stale messages deleted", deleted);
    }

    public CategorizationEvent buildEvent(Transaction transaction){
        // Build SQS event with just enough data for AI categorization
        return CategorizationEvent.builder()
                .transactionId(transaction.getId())
                .userId(transaction.getUserId())
                .description(transaction.getDescription())
                .amount(transaction.getAmount())
                .type(transaction.getType())
                .date(transaction.getDate())
                .source(TransactionSource.RECOVERY)
                .build();
    }
}
