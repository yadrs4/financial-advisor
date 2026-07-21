package com.financialadvisor.gateway.controller;

import com.financialadvisor.gateway.model.LoginRequest;
import com.financialadvisor.gateway.model.LoginResponse;
import com.financialadvisor.gateway.model.SessionResponse;
import com.financialadvisor.gateway.model.enums.UserType;
import com.financialadvisor.gateway.service.AuthService;
import com.financialadvisor.gateway.util.JwtUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @Value("${app.cookie.secure:true}")
    private boolean cookieSecure;

    @Value("${app.cookie.same-site:None}")
    private String cookieSameSite;

    @Value("${app.cookie.domain:}")
    private String cookieDomain;

    private static final String COOKIE_NAME = "fa_token";
    private final JwtUtil jwtUtil;

    @PostMapping("/login")
    public Mono<ResponseEntity<SessionResponse>> login(@Valid @RequestBody LoginRequest request,
                                                       ServerHttpResponse response,
                                                       ServerWebExchange exchange) {
        return authService.login(request)
                .flatMap(loginResponse -> {
                    addAuthCookie(response, loginResponse);
                    Mono<CsrfToken> csrfMono = exchange.getAttributeOrDefault(
                            CsrfToken.class.getName(), Mono.empty());
                    return csrfMono
                            .map(csrfToken -> ResponseEntity.ok(
                                    buildSessionResponse(loginResponse.getToken(), csrfToken.getToken())))
                            .switchIfEmpty(Mono.just(ResponseEntity.ok(
                                    buildSessionResponse(loginResponse.getToken(), null))));
                });
    }

    @PostMapping("/logout")
    public Mono<ResponseEntity<Void>> logout(ServerHttpResponse response, @RequestBody(required = false) String body) {
        clearAuthCookie(response);
        return Mono.just(ResponseEntity.noContent().build());
    }

    /**
     * Called by the frontend once on app load.
     */
    @GetMapping("/session")
    public Mono<ResponseEntity<SessionResponse>> session(ServerWebExchange exchange) {
        HttpCookie cookie = exchange.getRequest().getCookies().getFirst(COOKIE_NAME);

        if (cookie == null || cookie.getValue().isBlank()) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }

        try {
            Mono<CsrfToken> csrfMono = exchange.getAttributeOrDefault(CsrfToken.class.getName(), Mono.empty());
            return csrfMono
                    .map(csrfToken -> ResponseEntity.ok(buildSessionResponse(cookie.getValue(), csrfToken.getToken())))
                    .switchIfEmpty(Mono.just(ResponseEntity.ok(buildSessionResponse(cookie.getValue(), null))));
        } catch (JwtException e) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
    }

    private void addAuthCookie(ServerHttpResponse response, LoginResponse loginResponse) {
        ResponseCookie.ResponseCookieBuilder builder = ResponseCookie.from(COOKIE_NAME, loginResponse.getToken())
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite(cookieSameSite)
                .path("/")
                .maxAge(Duration.ofMillis(loginResponse.getExpiresIn()));
        if (!cookieDomain.isBlank()) {
            builder.domain(cookieDomain);
        }
        response.addCookie(builder.build());
    }

    private void clearAuthCookie(ServerHttpResponse response) {
        ResponseCookie.ResponseCookieBuilder builder = ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite(cookieSameSite)
                .path("/")
                .maxAge(0);
        if (!cookieDomain.isBlank()) {
            builder.domain(cookieDomain);
        }
        response.addCookie(builder.build());
    }

    /**
     * Single source of truth for turning a JWT into a SessionResponse — used
     * by both /login and /session
     */
    private SessionResponse buildSessionResponse(String token, String csrfToken) {
        Claims claims = jwtUtil.validate(token);
        return SessionResponse.builder()
                .userId(claims.getSubject())
                .email(claims.get("email", String.class))
                .fullName(claims.get("fullName", String.class))
                .userType(UserType.valueOf(claims.get("userType", String.class)))
                .csrfToken(csrfToken)
                .build();
    }
}