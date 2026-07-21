package com.financialadvisor.alert.model.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;

/**
 * User notification preferences stored in PostgreSQL.

 * PostgreSQL used here for
 * simplicity — swapping to DynamoDB requires only changing
 * AlertPreferenceService.
 */
@Entity
@Table(name = "alert_preferences")
@Getter
@Setter
@NoArgsConstructor
public class AlertPreference {

    @Id
    @Column(name = "user_id")
    private String userId;

    // Stored as comma-separated: "EMAIL,SMS"
    @Column(name = "notification_types", nullable = false)
    private String notificationTypesRaw = "EMAIL";

    @Column(name = "warning_alerts", nullable = false)
    private boolean warningAlerts = true;

    @Column(name = "exceeded_alerts", nullable = false)
    private boolean exceededAlerts = true;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public List<String> getNotificationTypes() {
        return notificationTypesRaw == null || notificationTypesRaw.isBlank()
                ? List.of("EMAIL")
                : List.of(notificationTypesRaw.split(","));
    }

    public void setNotificationTypes(List<String> types) {
        this.notificationTypesRaw = String.join(",", types);
    }
}