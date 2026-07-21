package com.financialadvisor.alert.model.response;

import com.financialadvisor.alert.model.enums.AlertType;
import com.financialadvisor.alert.model.enums.Category;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
public class AlertResponse {
    private UUID id;
    private Category category;
    private AlertType alertType;
    private List<String> notificationTypes;  // ["EMAIL","SMS"]
    private String month;
    private BigDecimal limitAmount;
    private BigDecimal spentAmount;
    private double percentage;
    private LocalDateTime sentAt;
    private boolean superseded;  // UI can visually distinguish old-limit alerts
}