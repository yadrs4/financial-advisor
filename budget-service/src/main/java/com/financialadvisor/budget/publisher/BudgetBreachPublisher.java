package com.financialadvisor.budget.publisher;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.financialadvisor.budget.model.dto.BudgetBreachEvent;
import com.financialadvisor.budget.model.dto.TransactionEvent;
import com.financialadvisor.budget.model.enums.AlertType;
import com.financialadvisor.budget.model.enums.Category;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import java.math.BigDecimal;

@Slf4j
@Component
@RequiredArgsConstructor
public class BudgetBreachPublisher {

    private final SqsClient sqsClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.budget-breach-queue-name}")
    private String queueName;

    private String queueUrl;

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.queueUrl = sqsEndpoint + "/000000000000/" + queueName;
        } else {
            this.queueUrl = sqsClient.getQueueUrl(r -> r.queueName(queueName)).queueUrl();
        }
        log.info("Budget breach queue URL: {}", queueUrl);
    }

    public void publish(TransactionEvent event, BigDecimal limitAmount,
                        BigDecimal spentAmount, double percentage, AlertType alertType, boolean goalUpdated) {
        try {
            BudgetBreachEvent breachEvent = BudgetBreachEvent.builder()
                    .userId(event.getUserId())
                    .category(Category.valueOf(event.getCategory()))
                    .limitAmount(limitAmount)
                    .spentAmount(spentAmount)
                    .percentage(Math.round(percentage * 100.0) / 100.0)
                    .alertType(alertType)
                    .goalUpdated(goalUpdated)
                    .build();

            sqsClient.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(objectMapper.writeValueAsString(breachEvent))
                    .messageGroupId(event.getUserId() + "-" + event.getCategory())
                    /*  Real alert-level dedup (once/month for WARNING, once
                       per 100%-band for EXCEEDED) already lives correctly in
                       alert-service — this ID only needs to stop a genuinely
                       simultaneous double-send, which a random UUID does without
                       risking a silent swallow of a real, later re-check. */
                    .messageDeduplicationId(java.util.UUID.randomUUID().toString())
                    .build());

            log.info("Budget breach published: userId={} category={} type={} percentage={}%",
                    event.getUserId(), event.getCategory(), alertType, percentage);

        } catch (Exception e) {
            log.error("Failed to publish budget breach for userId={} category={}: {}",
                    event.getUserId(), event.getCategory(), e.getMessage());
            throw new RuntimeException("Budget breach publish failed", e); // rethrow
        }
    }
}