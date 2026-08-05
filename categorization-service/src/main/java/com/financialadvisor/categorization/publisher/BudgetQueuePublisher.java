package com.financialadvisor.categorization.publisher;


import com.financialadvisor.categorization.model.dto.TransactionCategorizationMessage;
import com.financialadvisor.categorization.model.enums.Category;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class BudgetQueuePublisher {

    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.budget-queue}")
    private String queueName;

    private String queueUrl;

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.queueUrl = sqsEndpoint + "/000000000000/" + queueName;
        } else {
            this.queueUrl = sqsClient.getQueueUrl(r -> r.queueName(queueName)).queueUrl();
        }
        log.info("Budget queue URL: {}", queueUrl);
    }

    /**
     * Publishes a categorized transaction event to budget-service.
     * budget-service uses this to track spend-per-category-per-user.
     */
    public void publish(TransactionCategorizationMessage message, Category category) {
        try {
            var payload = Map.of(
                    "transactionId",  message.getTransactionId().toString(),
                    "userId",         message.getUserId(),
                    "category",       category.name(),
                    "amount",         message.getAmount(),
                    "type",          message.getType(),
                    "date",          message.getDate()
            );

            String body = objectMapper.writeValueAsString(payload);

            sqsClient.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(body)
                    .messageGroupId(message.getUserId() + "-" + category.name())
                    /* MessageDeduplicationId must be unique per publish, not per
                   transaction — SQS tracks this value for at least 5 minutes
                   regardless of whether the earlier message was already
                   received and deleted. Reusing transactionId here means a
                   re-categorization published within 5 minutes of the original
                   (e.g. editing a transaction's description shortly after
                   creating it) is silently swallowed: SendMessage succeeds,
                   budget-service never receives anything. A random UUID per
                   call treats every genuine publish attempt as genuinely new;
                   MessageGroupId still governs ordering, so budget events for
                   the same user+category still process strictly in sequence. */
                    .messageDeduplicationId(java.util.UUID.randomUUID().toString())
                    .build());

            log.info("Published to budget-events-queue: userId={} , transactionId={}",
                    message.getUserId(), message.getTransactionId());

        } catch (Exception e) {
            log.error("Failed to publish to budget-events-queue for transactionId={}: {}",
                    message.getTransactionId(), e.getMessage());
            // Rethrow — consumer will NOT delete the SQS message.
            // Message retries automatically after visibility timeout.
            // After maxReceiveCount (3), moves to categorization-queue-dlq.fifo.
            // CloudWatch alarm monitors DLQ depth to alert on persistent failures.
            throw new RuntimeException("Budget Events queue publish failed", e);
        }
    }
}