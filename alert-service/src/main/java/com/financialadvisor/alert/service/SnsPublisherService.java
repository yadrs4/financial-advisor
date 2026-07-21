package com.financialadvisor.alert.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.financialadvisor.alert.model.dto.BudgetBreachEvent;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class SnsPublisherService {

    private final SnsClient snsClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${aws.sns.topic-arn:}")
    private String topicArn;

    public SnsPublisherService(SnsClient snsClient) {
        this.snsClient = snsClient;
    }

    @PostConstruct
    public void init() {
        log.info("SNS topic ARN: {}", topicArn);
    }

    /**
     * Single publish to SNS with notificationTypes as String.Array attribute.
     * SNS filter policies per subscriber check if their channel is in the array:

     *   SES subscriber filter:  { "notificationTypes": ["EMAIL"] }
     *   SMS subscriber filter:  { "notificationTypes": ["SMS"]   }

     * Adding PUSH later = new subscriber + filter policy only.
     * AlertService never changes.
     */
    public String publish(BudgetBreachEvent event, List<String> notificationTypes) {
        try {
            String notificationTypesJson = objectMapper.writeValueAsString(notificationTypes);

            PublishResponse response = snsClient.publish(PublishRequest.builder()
                    .topicArn(topicArn)
                    .message(buildMessage(event))
                    .subject(buildSubject(event))
                    .messageAttributes(Map.of(
                            "notificationTypes", MessageAttributeValue.builder()
                                    .dataType("String.Array")
                                    .stringValue(notificationTypesJson)  // ["EMAIL","SMS"]
                                    .build(),
                            "alertType", MessageAttributeValue.builder()
                                    .dataType("String")
                                    .stringValue(event.getAlertType().name())
                                    .build()
                    ))
                    .build());

            log.info("SNS published: userId={} category={} channels={} messageId={}",
                    event.getUserId(), event.getCategory(),
                    notificationTypes, response.messageId());

            return response.messageId();

        } catch (Exception e) {
            log.error("SNS publish failed: userId={} error={}", event.getUserId(), e.getMessage());
            throw new RuntimeException("SNS publish failed", e);
        }
    }

    private String buildSubject(BudgetBreachEvent event) {
        return event.getAlertType().name().equals("BUDGET_EXCEEDED")
                ? "🚨 Budget Exceeded — " + event.getCategory()
                : "⚠️ Budget Warning — " + event.getCategory();
    }

    private String buildMessage(BudgetBreachEvent event) {
        return """
                Financial Advisor Alert
                
                Alert Type : %s
                Category   : %s
                Spent      : $%.2f
                Limit      : $%.2f
                Usage      : %.1f%%
                
                %s
                """.formatted(
                event.getAlertType(),
                event.getCategory(),
                event.getSpentAmount(),
                event.getLimitAmount(),
                event.getPercentage(),
                event.getAlertType().name().equals("BUDGET_EXCEEDED")
                        ? "You have exceeded your budget limit for this category."
                        : "You are approaching your budget limit for this category."
        );
    }
}