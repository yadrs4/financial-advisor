package com.financialadvisor.gateway.filter;


import com.financialadvisor.gateway.util.JwtUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthFilter implements GlobalFilter, Ordered {

    private final JwtUtil jwtUtil;
    private static final String COOKIE_NAME = "fa_token";


    private static final String WEBSOCKET_CATEGORY_UPDATES_PATH = "/ws/category-updates";

    // Paths that bypass JWT validation
    private static final List<String> PUBLIC_PATHS = List.of(
            "/auth/login",
            "/actuator/health",
            "/swagger-ui",
            "/api-docs",
            "/internal/"
    );

    @Override
    public Mono<Void> filter(ServerWebExchange exchange,@NonNull GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();

        // Skip JWT check for public paths
        if (isPublicPath(path)) {
            return chain.filter(exchange);
        }

        String token = extractToken(exchange, path);

        // No token — reject immediately
        if (token == null) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }

        try {
            Claims claims = jwtUtil.validate(token);
            String userId = claims.getSubject();
            String userType = claims.get("userType", String.class);

            // Inject userId as header — downstream services read this
            // instead of parsing JWT themselves
            ServerHttpRequest mutatedRequest = exchange.getRequest()
                    .mutate()
                    .header("X-User-Id", userId)
                    .header("X-User-Type", userType != null ? userType : "")
                    .build();

            log.debug("JWT valid: userId={}, userType={}, path={}", userId, userType, path);

            return chain.filter(
                    exchange.mutate().request(mutatedRequest).build()
            );

        } catch (JwtException e) {
            log.warn("JWT validation failed: {}", e.getMessage());
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
            return exchange.getResponse().setComplete();
        }
    }

    /**
     * Cookie is now the primary mechanism, for both REST and WebSocket —
     * browsers attach cookies automatically to same-site requests, including
     * the WS upgrade handshake, which is what lets the old ?token= query-param
     * workaround become a fallback instead of the only option. Authorization
     * header stays supported too, for any non-browser client.
     */
    private String extractToken(ServerWebExchange exchange, String path) {
        HttpCookie cookie = exchange.getRequest().getCookies().getFirst(COOKIE_NAME);
        if (cookie != null && !cookie.getValue().isBlank()) {
            return cookie.getValue();
        }

        if (path.equals(WEBSOCKET_CATEGORY_UPDATES_PATH)) {
            String queryToken = exchange.getRequest().getQueryParams().getFirst("token");
            if (queryToken != null && !queryToken.isBlank()) {
                return queryToken;
            }
        }

        String authHeader = exchange.getRequest()
                .getHeaders()
                .getFirst(HttpHeaders.AUTHORIZATION);

        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }

        return null;
    }

    @Override
    public int getOrder() {
        return -1; // Run before all other filters
    }

    private boolean isPublicPath(String path) {
        return PUBLIC_PATHS.stream().anyMatch(path::startsWith);
    }
}