package com.financialadvisor.categorization.util;

import lombok.Getter;

@Getter
public class ApiResponse<T> {

    private final boolean success;
    private final T message;
    private final String error;

    private ApiResponse(boolean success, T message, String error) {
        this.success = success;
        this.message = message;
        this.error = error;
    }

    public static <T> ApiResponse<T> success(T message) {
        return new ApiResponse<>(true, message, null);
    }

    public static <T> ApiResponse<T> error(String error) {
        return new ApiResponse<>(false, null, error);
    }

}