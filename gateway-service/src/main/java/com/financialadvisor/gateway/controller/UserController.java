package com.financialadvisor.gateway.controller;

import com.financialadvisor.gateway.model.UserProfileResponse;
import com.financialadvisor.gateway.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * Internal-only endpoint. Bypasses JwtAuthFilter (see InternalRequestFilter)
 * and instead requires X-Internal-Secret header to match the configured internal secret.
 */
@RestController
@RequestMapping("/internal/users")
@RequiredArgsConstructor
public class UserController {

    private final UserRepository userRepository;

    @GetMapping("/{userId}")
    public Mono<UserProfileResponse> getUserProfile(@PathVariable String userId) {
        UUID id;
        try {
            id = UUID.fromString(userId);
        } catch (IllegalArgumentException e) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid userId"));
        }

        return userRepository.findById(id)
                .map(user -> UserProfileResponse.builder()
                        .userId(user.getId().toString())
                        .displayName(user.getFullName())
                        .email(user.getEmail())
                        .build())
                .switchIfEmpty(Mono.error(
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found: " + userId)));
    }
}