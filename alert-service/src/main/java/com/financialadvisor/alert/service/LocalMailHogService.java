package com.financialadvisor.alert.service;

import com.financialadvisor.alert.model.dto.BudgetBreachEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@Profile("!prod")
@RequiredArgsConstructor

/**
 * For Local environment, a local SMTP server like MailHog
 * is used here for testing email sending functionality.
 * for prod - SNS/SES is used
 */
public class LocalMailHogService {

    private final JavaMailSender mailSender;

    @Value("${alert.demo-email}")
    private String toEmail;

    public void sendAlert(BudgetBreachEvent event) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom("alerts@finance-advisor.local");
            message.setTo(toEmail);
            message.setSubject(event.getAlertType().name().equals("BUDGET_EXCEEDED")
                    ? "🚨 Budget Exceeded — " + event.getCategory()
                    : "⚠️ Budget Warning — " + event.getCategory());
            message.setText("""
                    Finance Advisor Alert
                    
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
            ));

            mailSender.send(message);
            log.info("Email sent: to={} category={} alertType={}",
                    toEmail, event.getCategory(), event.getAlertType());

        } catch (Exception e) {
            log.error("Email send failed: to={} error={}", toEmail, e.getMessage());
            // Don't rethrow — SNS publish already succeeded
        }
    }
}