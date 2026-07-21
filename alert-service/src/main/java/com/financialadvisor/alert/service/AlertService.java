package com.financialadvisor.alert.service;

import com.financialadvisor.alert.model.dto.BudgetBreachEvent;
import com.financialadvisor.alert.model.entity.Alert;
import com.financialadvisor.alert.model.entity.AlertPreference;
import com.financialadvisor.alert.model.enums.AlertType;
import com.financialadvisor.alert.model.enums.NotificationType;
import com.financialadvisor.alert.model.response.AlertResponse;
import com.financialadvisor.alert.repository.AlertRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class AlertService {

    private final AlertRepository alertRepository;
    private final SnsPublisherService snsPublisherService;
    private final AlertPreferenceService alertPreferenceService;

    // For local env email testing
    private final Optional<LocalMailHogService> mailHogService;

    @Transactional
    public void process(BudgetBreachEvent event) {
        String currentMonth = YearMonth.now().toString();

        // Load from PostgreSQL — defaults to EMAIL only if no preferences saved
        AlertPreference prefs = alertPreferenceService.getOrDefault(event.getUserId());

        if (event.getAlertType() == AlertType.BUDGET_WARNING && !prefs.isWarningAlerts()) {
            log.debug("WARNING alerts disabled for userId={}", event.getUserId());
            return;
        }

        if (event.getAlertType() == AlertType.BUDGET_EXCEEDED && !prefs.isExceededAlerts()) {
            log.debug("EXCEEDED alerts disabled for userId={}", event.getUserId());
            return;
        }

        if (prefs.getNotificationTypes().isEmpty()) {
            log.debug("No notification channels for userId={}", event.getUserId());
            return;
        }

         // On every breach event — transaction-triggered or goal-triggered
        // If the incoming limitAmount differs from the last saved alert's
        // limitAmount for this category+month, the budget goal limit was
        // changed — supersede old alerts so new thresholds evaluate cleanly.
        // Old alerts remain visible in history with superseded=true.
        Optional<Alert> lastAlert = alertRepository
                .findTopByUserIdAndCategoryAndMonthOrderBySentAtDesc(
                        event.getUserId(), event.getCategory(), currentMonth);

        if (lastAlert.isPresent() &&
                lastAlert.get().getLimitAmount().compareTo(event.getLimitAmount()) != 0) {
            log.info("Limit changed detected: userId={} category={} oldLimit={} newLimit={} — superseding",
                    event.getUserId(), event.getCategory(),
                    lastAlert.get().getLimitAmount(), event.getLimitAmount());
            alertRepository.supersedByUserIdAndCategoryAndMonth(
                    event.getUserId(), event.getCategory(), currentMonth);
        }

        /**
         * WARNING: fire once per user/category/month — excluding superseded alerts.
         * Superseded alerts (created before a limit change — budget goal update) are ignored so a
         * new WARNING can fire against the updated limit.
         */
        if (event.getAlertType() == AlertType.BUDGET_WARNING) {
            if (alertRepository.existsByUserIdAndCategoryAndMonthAndAlertTypeAndSupersededFalse(
                    event.getUserId(), event.getCategory(),
                    currentMonth, AlertType.BUDGET_WARNING)) {
                log.info("Duplicate WARNING alert skipped: userId={} category={} month={}",
                        event.getUserId(), event.getCategory(), currentMonth);
                return;
            }
        }

        /**
         * EXCEEDED: allow re-notification as overage grows — each additional
         * full 100-percentage-point band crossed (100-199%, 200-299%, etc.)
         * gets its own alert, since going from $150 over to $10,000 over is
         * materially different and shouldn't be silenced after the first hit.
         * Superseded alerts are excluded so band comparison resets after a
         * limit change.
         */
        if (event.getAlertType() == AlertType.BUDGET_EXCEEDED) {
            Optional<Alert> lastExceeded = alertRepository
                    .findTopByUserIdAndCategoryAndMonthAndAlertTypeAndSupersededFalseOrderByPercentageDesc(
                            event.getUserId(), event.getCategory(),
                            currentMonth, AlertType.BUDGET_EXCEEDED);

            int currentBand = (int) (event.getPercentage() / 100.0);
            int lastBand = lastExceeded
                    .map(a -> (int) (a.getPercentage() / 100.0))
                    .orElse(0);

            if (lastExceeded.isPresent() && currentBand <= lastBand) {
                log.info("EXCEEDED re-notify threshold not reached: userId={} category={} currentBand={} lastBand={}",
                        event.getUserId(), event.getCategory(), currentBand, lastBand);
                return;
            }
        }

        String snsMessageId = snsPublisherService.publish(event, prefs.getNotificationTypes());

        // For local env testing only
        if (prefs.getNotificationTypes().contains(NotificationType.EMAIL.toString())) {
            mailHogService.ifPresent(svc -> svc.sendAlert(event));
        }

        Alert alert = new Alert();
        alert.setUserId(event.getUserId());
        alert.setCategory(event.getCategory());
        alert.setAlertType(event.getAlertType());
        alert.setMonth(currentMonth);
        alert.setLimitAmount(event.getLimitAmount());
        alert.setSpentAmount(event.getSpentAmount());
        alert.setPercentage(event.getPercentage());
        alert.setSnsMessageId(snsMessageId);
        alert.setNotificationTypes(prefs.getNotificationTypes());
        alert.setSuperseded(false);

        alertRepository.save(alert);

        log.info("Alert saved: userId={} category={} alertType={} percentage={}% channels={} goalUpdated={} snsMessageId={}",
                event.getUserId(), event.getCategory(),
                event.getAlertType(), event.getPercentage(),
                prefs.getNotificationTypes(), event.isGoalUpdated(), snsMessageId);
    }

    public List<AlertResponse> getAlerts(String userId) {
        return alertRepository.findByUserIdOrderBySentAtDesc(userId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    public List<AlertResponse> getAlertsByMonth(String userId, String month) {
        return alertRepository.findByUserIdAndMonthOrderBySentAtDesc(userId, month)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    private AlertResponse toResponse(Alert alert) {
        return AlertResponse.builder()
                .id(alert.getId())
                .category(alert.getCategory())
                .alertType(alert.getAlertType())
                .notificationTypes(alert.getNotificationTypes())
                .month(alert.getMonth())
                .limitAmount(alert.getLimitAmount())
                .spentAmount(alert.getSpentAmount())
                .percentage(alert.getPercentage())
                .sentAt(alert.getSentAt())
                .superseded(alert.isSuperseded())
                .build();
    }
}