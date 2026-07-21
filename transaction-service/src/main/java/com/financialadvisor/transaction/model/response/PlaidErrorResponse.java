package com.financialadvisor.transaction.model.response;

import lombok.Data;

@Data
public class PlaidErrorResponse {
    private String error_type;
    private String error_code;
    private String error_message;
    private String display_message;
    private String request_id;
}