package com.financialadvisor.alert.model.entity;

import com.financialadvisor.alert.model.enums.AlertType;
import com.financialadvisor.alert.model.enums.Category;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "alerts")
@Getter
@Setter
@NoArgsConstructor
public class Alert {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Category category;

    @Enumerated(EnumType.STRING)
    @Column(name = "alert_type", nullable = false)
    private AlertType alertType;

    // Stores which channels were notified
    // Stored as comma-separated string, converted at app layer
    @Column(name = "notification_types", nullable = false)
    private String notificationTypes;  // stored as "EMAIL,SMS"

    /**
     * True when this alert was created under a different budget limit than
     * the current one. Superseded alerts are preserved in history but excluded
     * from dedup checks — allowing fresh alerts to fire after a limit change.
     */
    @Column(nullable = false)
    private boolean superseded = false;

    @Transient
    public List<String> getNotificationTypes() {
        return notificationTypes == null ? List.of()
                : List.of(notificationTypes.split(","));
    }

    public void setNotificationTypes(List<String> types) {
        this.notificationTypes = String.join(",", types);
    }

    @Column(nullable = false)
    private String month;

    @Column(name = "limit_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal limitAmount;

    @Column(name = "spent_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal spentAmount;

    @Column(nullable = false)
    private double percentage;

    @Column(name = "sns_message_id")
    private String snsMessageId;

    @Column(name = "sent_at", updatable = false)
    private LocalDateTime sentAt;

    @PrePersist
    protected void onCreate() {
        sentAt = LocalDateTime.now();
    }
}