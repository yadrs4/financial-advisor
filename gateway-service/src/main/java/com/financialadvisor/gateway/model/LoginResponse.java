package com.financialadvisor.gateway.model;

import com.financialadvisor.gateway.model.enums.UserType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LoginResponse {

    private String token;
    private String userId;
    private String email;
    private String fullName;
    private UserType userType;
    private long expiresIn;     // milliseconds
}