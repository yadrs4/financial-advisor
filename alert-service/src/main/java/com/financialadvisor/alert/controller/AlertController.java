package com.financialadvisor.alert.controller;

import com.financialadvisor.alert.model.request.AlertPreferenceRequest;
import com.financialadvisor.alert.model.response.AlertPreferenceResponse;
import com.financialadvisor.alert.model.response.AlertResponse;
import com.financialadvisor.alert.service.AlertPreferenceService;
import com.financialadvisor.alert.service.AlertService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Slf4j
@RestController
@RequiredArgsConstructor
public class AlertController {

    private final AlertService alertService;
    private final AlertPreferenceService alertPreferenceService;

    // ── Alert history ─────────────────────────────────────────────────

    @GetMapping("/api/alerts")
    public ResponseEntity<List<AlertResponse>> getAlerts(
            @RequestHeader("X-User-Id") String userId,
            @RequestParam(required = false) String month) {
        log.debug("GET /api/alerts — userId={} month={}", userId, month);
        List<AlertResponse> alerts = month != null
                ? alertService.getAlertsByMonth(userId, month)
                : alertService.getAlerts(userId);
        return ResponseEntity.ok(alerts);
    }

    // ── Preferences ───────────────────────────────────────────────────

    @GetMapping("/api/alerts/preferences")
    public ResponseEntity<AlertPreferenceResponse> getPreferences(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType
            ) {
        log.debug("PUT /api/alerts/preferences — userId={}, userType={}", userId, userType);
        return ResponseEntity.ok(alertPreferenceService.get(userId));
    }

    @PutMapping("/api/alerts/preferences")
    public ResponseEntity<AlertPreferenceResponse> updatePreferences(
            @RequestHeader("X-User-Id") String userId,
            @Valid @RequestBody AlertPreferenceRequest request) {
        log.debug("PUT /api/alerts/preferences — userId={}", userId);
        return ResponseEntity.ok(alertPreferenceService.upsert(userId, request));
    }
}