package com.financialadvisor.budget.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.financialadvisor.budget.model.dto.TransactionEvent;
import com.financialadvisor.budget.service.BudgetCheckService;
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

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class BudgetEventConsumer {

    private final SqsClient sqsClient;
    private final BudgetCheckService budgetCheckService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.budget-queue-name}")
    private String queueName;

    private String queueUrl;

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.queueUrl = sqsEndpoint + "/000000000000/" + queueName;
        } else {
            this.queueUrl = sqsClient.getQueueUrl(r -> r.queueName(queueName)).queueUrl();
        }
        log.info("Budget event queue URL: {}", queueUrl);
    }

    @Scheduled(fixedDelay = 5000)
    public void poll() {
        List<Message> messages = sqsClient.receiveMessage(
                ReceiveMessageRequest.builder()
                        .queueUrl(queueUrl)
                        .maxNumberOfMessages(10)
                        .waitTimeSeconds(10)
                        .build()
        ).messages();

        for (Message message : messages) {
            try {
                log.info("Budget event received: {}", message.messageId());

                TransactionEvent event = objectMapper.readValue(
                        message.body(), TransactionEvent.class);

                budgetCheckService.check(event);

                sqsClient.deleteMessage(DeleteMessageRequest.builder()
                        .queueUrl(queueUrl)
                        .receiptHandle(message.receiptHandle())
                        .build());

                log.info("Budget event processed and deleted: {}", message.messageId());

            } catch (Exception e) {
                log.error("Failed to process budget event {}: {}",
                        message.messageId(), e.getMessage());
                // Do NOT delete — retries automatically after visibility timeout
            }
        }
    }
}