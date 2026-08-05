package com.financialadvisor.alert.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.financialadvisor.alert.model.dto.BudgetBreachEvent;
import com.financialadvisor.alert.service.AlertService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class BudgetBreachConsumer {

    private final SqsClient sqsClient;
    private final AlertService alertService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.budget-breach-queue-name}")
    private String queueName;

    private String queueUrl;

    // Bounded pool for cross-group fan-out — sized generously above the
    // 10-message-per-poll cap, matching the same pattern already used
    // for categorization-service's write-back parallelization.
    private final ExecutorService groupExecutor = Executors.newFixedThreadPool(10);

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.queueUrl = sqsEndpoint + "/000000000000/" + queueName;
        } else {
            this.queueUrl = sqsClient.getQueueUrl(r -> r.queueName(queueName)).queueUrl();
        }
        log.info("Budget breach consumer queue URL: {}", queueUrl);
    }

    @PreDestroy
    public void shutdown() {
        groupExecutor.shutdown();
        try {
            if (!groupExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                groupExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            groupExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Groups the received batch by MessageGroupId (userId-category) and
     * processes different groups concurrently, but messages WITHIN the
     * same group strictly sequentially — SQS's own FIFO guarantee only
     * covers delivery order, not what a consumer does with a batch once
     * it's already in hand. Blindly parallelizing an entire received
     * batch would let two messages sharing a group (e.g. a transaction
     * breach and a goal-update breach for the same user+category,
     * landing in the same poll) race against each other in the
     * supersede-check logic, reintroducing the exact race the FIFO
     * grouping was meant to prevent in the first place.
     */
    @Scheduled(fixedDelay = 5000)
    public void poll() {
        List<Message> messages;
        try {
            messages = sqsClient.receiveMessage(
                    ReceiveMessageRequest.builder()
                            .queueUrl(queueUrl)
                            .maxNumberOfMessages(10)
                            .waitTimeSeconds(10)
                            .messageSystemAttributeNames(MessageSystemAttributeName.MESSAGE_GROUP_ID)
                            .build()
            ).messages();
        } catch (Exception e) {
            log.error("Failed to poll budget-breach-queue: {}", e.getMessage(), e);
            return; // don't let a transient receive failure kill the next scheduled tick
        }

        if (messages.isEmpty()) {
            return;
        }

        Map<String, List<Message>> byGroup = messages.stream()
                .collect(Collectors.groupingBy(
                        m -> m.attributes().getOrDefault(
                                MessageSystemAttributeName.MESSAGE_GROUP_ID, "unknown-group")));

        List<CompletableFuture<Void>> futures = byGroup.values().stream()
                .map(groupMessages -> CompletableFuture.runAsync(
                        () -> processGroupSequentially(groupMessages), groupExecutor))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    private void processGroupSequentially(List<Message> groupMessages) {
        for (Message message : groupMessages) {
            try {
                log.info("Budget breach event received: {}", message.messageId());

                BudgetBreachEvent event = objectMapper.readValue(
                        message.body(), BudgetBreachEvent.class);

                alertService.process(event);

                sqsClient.deleteMessage(DeleteMessageRequest.builder()
                        .queueUrl(queueUrl)
                        .receiptHandle(message.receiptHandle())
                        .build());

                log.info("Budget breach event processed and deleted: {}", message.messageId());

            } catch (Exception e) {
                log.error("Failed to process budget breach event {}: {}",
                        message.messageId(), e.getMessage());
                // Not deleted — retries automatically after visibility timeout. Left
                // alone here (not re-thrown), so a failure on one message
                // in this group doesn't abort the rest of the same
                // group's sequential processing.
            }
        }
    }
}