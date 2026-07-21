package com.financialadvisor.transaction.controller;

import com.financialadvisor.transaction.model.request.PlaidExchangeTokenRequest;
import com.financialadvisor.transaction.model.response.PlaidLinkTokenResponse;
import com.financialadvisor.transaction.model.response.PlaidStatusResponse;
import com.financialadvisor.transaction.service.PlaidService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * PREMIUM_USER only. Primary enforcement happens at gateway-service via
 * UserPermissionFilter (blocking /api/plaid/** for VIEW_ONLY/DEMO_USER).
 * X-User-Type is also checked here as a defense-in-depth backstop, since
 * this endpoint touches real (Sandbox) external credentials.
 */
@Slf4j
@RestController
@RequestMapping("/api/plaid")
@RequiredArgsConstructor
public class PlaidController {

    private final PlaidService plaidService;

    @PostMapping("/link-token")
    @Operation(summary = "Create a Plaid Link token to start the bank-connection flow")
    public Mono<PlaidLinkTokenResponse> createLinkToken(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType) {

        log.info("POST /api/plaid/link-token — userId={}, userType={}", userId, userType);
        return plaidService.createLinkToken(UUID.fromString(userId))
                .map(token -> PlaidLinkTokenResponse.builder().linkToken(token).build());
    }

    @PostMapping("/exchange-token")
    @Operation(summary = "Exchange a Plaid Link public_token for a stored access_token")
    public Mono<PlaidStatusResponse> exchangePublicToken(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType,
            @Valid @RequestBody PlaidExchangeTokenRequest request) {

        log.info("POST /api/plaid/exchange-token — userId={}, userType={}", userId, userType);
        return plaidService.exchangeAndStore(UUID.fromString(userId), request.getPublicToken())
                .map(status -> PlaidStatusResponse.builder().status(status).build());
    }

    // status  returns the enum, plus a new /reactivate endpoint
    @GetMapping("/status")
    @Operation(summary = "Check whether the current user has a linked Plaid item")
    public Mono<PlaidStatusResponse> getStatus(@RequestHeader("X-User-Id") String userId,
              @RequestHeader(value = "X-User-Type", required = false) String userType) {

        log.info("GET /api/plaid/status — userId={}, userType={}", userId, userType);

        return plaidService.getStatus(UUID.fromString(userId))
                .map(status -> PlaidStatusResponse.builder().status(status).build());
    }

    @PostMapping("/disconnect")
    @Operation(summary = "Pause syncing for the current user's linked Plaid item")
    public Mono<PlaidStatusResponse> disconnect(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "X-User-Type", required = false) String userType) {

        log.info("POST /api/plaid/disconnect — userId={}, userType={}", userId, userType);
        return plaidService.disconnect(UUID.fromString(userId))
                .map(status -> PlaidStatusResponse.builder().status(status).build());
    }

    @PostMapping("/reactivate")
    public Mono<PlaidStatusResponse> reactivate(@RequestHeader("X-User-Id") String userId,
                                                @RequestHeader(value = "X-User-Type", required = false) String userType) {

        log.info("POST /api/plaid/reactivate — userId={}, userType={}", userId, userType);
        return plaidService.reactivate(UUID.fromString(userId))
                .map(status -> PlaidStatusResponse.builder().status(status).build());
    }

    @PostMapping("/update-link-token")
    public Mono<PlaidLinkTokenResponse> createUpdateModeLinkToken(@RequestHeader("X-User-Id") String userId,
                                                                  @RequestHeader(value = "X-User-Type", required = false) String userType) {

        log.info("POST /api/plaid/update-link-token — userId={}, userType={}", userId, userType);

        return plaidService.createUpdateModeLinkToken(UUID.fromString(userId))
                .map(token -> PlaidLinkTokenResponse.builder().linkToken(token).build());
    }
}