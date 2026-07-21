package com.financialadvisor.alert.model.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
public class AlertPreferenceRequest {


    @NotNull
    private List<String> notificationTypes;

    private boolean warningAlerts = true;
    private boolean exceededAlerts = true;

    @AssertTrue(message = "Invalid notification type. Valid values: EMAIL, SMS")
    public boolean isValidNotificationTypes() {
        if (notificationTypes == null) return true; // handled by @NotNull
        return notificationTypes.stream()
                .allMatch(t -> t.equals("EMAIL") || t.equals("SMS"));
    }
}