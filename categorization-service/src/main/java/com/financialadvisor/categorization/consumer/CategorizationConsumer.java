package com.financialadvisor.categorization.consumer;

import com.financialadvisor.categorization.model.dto.TransactionCategorizationMessage;
import com.financialadvisor.categorization.model.enums.TransactionSource;
import com.financialadvisor.categorization.service.CategorizationService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Component
@RequiredArgsConstructor
public class CategorizationConsumer {

    private final SqsClient sqsClient;
    private final CategorizationService categorizationService;
    private final JsonMapper jsonMapper;

    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.categorization-queue}")
    private String queueName;

    private String queueUrl;

    private final Map<TransactionSource, List<PendingMessage>> backgroundBuffer = new ConcurrentHashMap<>();
    private final Map<TransactionSource, Instant> lastActivity = new ConcurrentHashMap<>();
    private static final int BACKGROUND_BATCH_CAP = 30;
    private static final Duration BACKGROUND_IDLE_FLUSH = Duration.ofSeconds(3);
    private static final Set<TransactionSource> IMMEDIATE_SOURCES =
            Set.of(TransactionSource.MANUAL, TransactionSource.CSV_IMPORT , TransactionSource.PLAID_SYNC_LIVE);

    private record PendingMessage(TransactionCategorizationMessage payload, Message sqsMessage) {}

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.queueUrl = sqsEndpoint + "/000000000000/" + queueName;
        } else {
            this.queueUrl = sqsClient.getQueueUrl(r -> r.queueName(queueName)).queueUrl();
        }
        log.info("Categorization queue URL: {}", queueUrl);
    }

    /**
     * Polls SQS every 5 seconds, receiving up to 10 messages at once (SQS's
     * own hard cap — not something this code controls). MANUAL,
     * CSV_IMPORT and PLAID_SYNC_LIVE messages are latency-sensitive (a user is watching a
     * spinner) and are categorized immediately, per-poll, exactly as
     * before.
     * PLAID_SYNC, SEEDING, and RECOVERY messages are background work
     * with no one watching — they accumulate across multiple polls and are
     * sent to Claude either once BACKGROUND_BATCH_CAP is reached or once
     * idle for BACKGROUND_IDLE_FLUSH, whichever comes first — bounded at
     * 30 rather than growing unboundedly, so a single Claude call's
     * max_tokens can be sized reliably instead of risking truncation on an
     * arbitrarily large run.
     *
     */
    @Scheduled(fixedDelay = 5000)
    public void poll() {
        List<Message> messages = sqsClient.receiveMessage(
                ReceiveMessageRequest.builder()
                        .queueUrl(queueUrl)
                        .maxNumberOfMessages(10)
                        .waitTimeSeconds(10)
                        .build()
        ).messages();

        List<PendingMessage> immediateBatch = new ArrayList<>();

        for (Message sqsMessage : messages) {
            TransactionCategorizationMessage payload;
            try {
                payload = jsonMapper.readValue(sqsMessage.body(), TransactionCategorizationMessage.class);
            } catch (Exception e) {
                log.error("Failed to deserialize SQS message {}: {}", sqsMessage.messageId(), e.getMessage());
                continue; // left alone — retries via visibility timeout
            }

            PendingMessage pending = new PendingMessage(payload, sqsMessage);

            if (IMMEDIATE_SOURCES.contains(payload.getSource())) {
                immediateBatch.add(pending); // still naturally capped at 10 by receiveMessage itself
            } else {
                List<PendingMessage> buffer = backgroundBuffer.computeIfAbsent(
                        payload.getSource(), k -> new CopyOnWriteArrayList<>());
                buffer.add(pending);
                lastActivity.put(payload.getSource(), Instant.now());

                // Size-based flush takes priority over idle-timeout — a fast,
                // large sync shouldn't have to go quiet first just to be
                // chunked into a safely-sized batch.
                if (buffer.size() >= BACKGROUND_BATCH_CAP) {
                    List<PendingMessage> batch = new ArrayList<>(buffer);
                    buffer.clear();
                    log.info("Background {} buffer hit cap ({}) — flushing immediately",
                            payload.getSource(), BACKGROUND_BATCH_CAP);
                    processBatch(batch);
                }
            }
        }

        if (!immediateBatch.isEmpty()) {
            log.info("Processing {} immediate (MANUAL/CSV_IMPORT/PLAID_SYNC_LIVE) messages", immediateBatch.size());
            processBatch(immediateBatch);
        }

        flushIdleBackgroundBuffers(); // catches the tail end under 30
    }

    private void flushIdleBackgroundBuffers() {
        for (TransactionSource source : backgroundBuffer.keySet()) {
            List<PendingMessage> pending = backgroundBuffer.get(source);
            Instant last = lastActivity.get(source);

            if (pending == null || pending.isEmpty() || last == null) {
                continue;
            }

            if (Duration.between(last, Instant.now()).compareTo(BACKGROUND_IDLE_FLUSH) >= 0) {
                List<PendingMessage> batch = new ArrayList<>(pending);
                pending.clear();

                log.info("Flushing idle {} buffer — {} accumulated transactions, one Claude call",
                        source, batch.size());
                processBatch(batch);
            }
        }
    }

    private void processBatch(List<PendingMessage> batch) {
        Map<UUID, Message> sqsMessagesById = new HashMap<>();
        List<TransactionCategorizationMessage> payloads = new ArrayList<>();

        for (PendingMessage pending : batch) {
            payloads.add(pending.payload());
            sqsMessagesById.put(pending.payload().getTransactionId(), pending.sqsMessage());
        }

        Set<UUID> succeeded = payloads.size() == 1
                ? categorizationService.categorizeSingle(payloads.getFirst())
                : categorizationService.categorizeBatch(payloads);

        for (UUID transactionId : succeeded) {
            Message sqsMessage = sqsMessagesById.get(transactionId);
            sqsClient.deleteMessage(DeleteMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .receiptHandle(sqsMessage.receiptHandle())
                    .build());
            log.info("SQS message deleted: {}", sqsMessage.messageId());
        }

        int failedCount = payloads.size() - succeeded.size();
        if (failedCount > 0) {
            log.warn("{} of {} messages in this batch were not deleted — will automatically retry after visibility timeout",
                    failedCount, payloads.size());
        }
    }
}