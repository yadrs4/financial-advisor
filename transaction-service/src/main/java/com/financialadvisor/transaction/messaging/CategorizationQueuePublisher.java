package com.financialadvisor.transaction.messaging;

import com.financialadvisor.transaction.model.response.CategorizationEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

@Slf4j
@Component
@RequiredArgsConstructor
public class CategorizationQueuePublisher {

    private final SqsAsyncClient sqsAsyncClient;
    private final ObjectMapper objectMapper;

    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.categorization-queue}")
    private String queueName;

    private String queueUrl;

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.queueUrl = sqsEndpoint + "/000000000000/" + queueName;
        } else {
            // Real AWS — resolve normally
            this.queueUrl = sqsAsyncClient.getQueueUrl(r -> r.queueName(queueName))
                    .join()
                    .queueUrl();
        }
        log.info("Resolved categorization queue URL: {}", queueUrl);
    }

    /**
     * Publishes a transaction event to the categorization-queue.
     * Called after a transaction is saved with PENDING category.
     * Returns Mono<Void> so it can be chained in the WebFlux pipeline.
     */
    public Mono<Void> publish(CategorizationEvent event) {
        return Mono.fromCallable(() -> serializeEvent(event))
                .flatMap(messageBody ->
                        Mono.fromFuture(
                                sqsAsyncClient.sendMessage(
                                        SendMessageRequest.builder()
                                                .queueUrl(queueUrl)
                                                .messageBody(messageBody)
                                                /* MessageGroupId: transactionId — this is
                                                   what governs ORDERING within FIFO, and every
                                                   categorization attempt for the same transaction
                                                   should process one at a time. */
                                                .messageGroupId(event.getTransactionId().toString())
                                                /* MessageDeduplicationId must be unique per
                                                   publish, not per transaction — SQS tracks this
                                                   value indefinitely (not just while the message
                                                   is in-flight), so reusing transactionId here
                                                   means a re-categorization request published
                                                   within 5 minutes of the ORIGINAL creation event
                                                   is silently swallowed: SendMessage succeeds,
                                                   nothing is ever delivered. A random UUID per
                                                   call means every genuine publish attempt is
                                                   treated as genuinely new. */
                                                .messageDeduplicationId(java.util.UUID.randomUUID().toString())
                                                .build()
                                )
                        )
                )
                .doOnSuccess(result ->
                        log.info("Published to categorization-queue: transactionId={}, userId={} ",
                                event.getTransactionId(), event.getUserId())
                )
                .doOnError(error ->
                        log.error("Failed to publish to categorization-queue: transactionId={}, error={}",
                                event.getTransactionId(), error.getMessage())
                )
                .then()
                .subscribeOn(Schedulers.boundedElastic());
    }

    private String serializeEvent(CategorizationEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize CategorizationEvent", e);
        }
    }
}
