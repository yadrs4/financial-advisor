package com.financialadvisor.alert.model.response;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class AlertPreferenceResponse {
    private String userId;
    private List<String> notificationTypes;
    private boolean warningAlerts;
    private boolean exceededAlerts;
}