package com.financialadvisor.budget.publisher;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class InsightTouchPublisher {

    private final SqsClient sqsClient;
    private final JsonMapper jsonMapper;

    @Value("${aws.sqs.endpoint:}")
    private String sqsEndpoint;

    @Value("${aws.sqs.insight-touch-queue-name}")
    private String queueName;

    private String queueUrl;

    @PostConstruct
    public void init() {
        if (sqsEndpoint != null && !sqsEndpoint.isBlank()) {
            this.queueUrl = sqsEndpoint + "/000000000000/" + queueName;
        } else {
            this.queueUrl = sqsClient.getQueueUrl(r -> r.queueName(queueName)).queueUrl();
        }
        log.info("Insight touch queue URL: {}", queueUrl);
    }

    /**
     * Fire-and-forget: notifies insight-service that this user's
     * transaction/budget data changed, without blocking whatever
     * spend_summary write triggered it. Failure here should never fail
     * the caller's transaction — a missed touch means insight-service's
     * cache stays fresh-looking until its 24h TTL naturally expires and
     * self-corrects, not a data-integrity problem.
     */
    public void publish(String userId) {
        try {
            String body = jsonMapper.writeValueAsString(Map.of(
                    "userId", userId,
                    "changedAt", Instant.now().toString()
            ));

            sqsClient.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(body)
                    .build());

            log.debug("Insight touch published for userId={}", userId);

        } catch (Exception e) {
            log.warn("Failed to publish insight touch for userId={}: {}", userId, e.getMessage());
        }
    }
}