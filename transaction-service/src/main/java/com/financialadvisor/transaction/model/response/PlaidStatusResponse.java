package com.financialadvisor.transaction.model.response;

import com.financialadvisor.transaction.model.enums.PlaidLinkStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlaidStatusResponse {
    private PlaidLinkStatus status;
}