package com.financialadvisor.alert.service;

import com.financialadvisor.alert.model.entity.AlertPreference;
import com.financialadvisor.alert.model.request.AlertPreferenceRequest;
import com.financialadvisor.alert.model.response.AlertPreferenceResponse;
import com.financialadvisor.alert.repository.AlertPreferenceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class AlertPreferenceService {

    private final AlertPreferenceRepository alertPreferenceRepository;

    /**
     * Fetch preferences for user.
     * If no preferences saved yet — returns defaults (EMAIL only, all alerts on).
     * This is the only method AlertService calls — swapping to DynamoDB
     * means only this method changes.
     */
    public AlertPreference getOrDefault(String userId) {
        return alertPreferenceRepository.findById(userId)
                .orElseGet(() -> defaultPreference(userId));
    }

    public AlertPreferenceResponse upsert(String userId, AlertPreferenceRequest request) {
        AlertPreference pref = alertPreferenceRepository.findById(userId)
                .orElseGet(() -> defaultPreference(userId));

        pref.setNotificationTypes(request.getNotificationTypes());
        pref.setWarningAlerts(request.isWarningAlerts());
        pref.setExceededAlerts(request.isExceededAlerts());

        return toResponse(alertPreferenceRepository.save(pref));
    }

    public AlertPreferenceResponse get(String userId) {
        return toResponse(getOrDefault(userId));
    }

    private AlertPreference defaultPreference(String userId) {
        AlertPreference pref = new AlertPreference();
        pref.setUserId(userId);
        pref.setNotificationTypes(List.of("EMAIL"));
        pref.setWarningAlerts(true);
        pref.setExceededAlerts(true);
        return pref;
    }

    private AlertPreferenceResponse toResponse(AlertPreference pref) {
        return AlertPreferenceResponse.builder()
                .userId(pref.getUserId())
                .notificationTypes(pref.getNotificationTypes())
                .warningAlerts(pref.isWarningAlerts())
                .exceededAlerts(pref.isExceededAlerts())
                .build();
    }
}