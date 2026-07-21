package com.financialadvisor.gateway.filter;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * General per-user rate limit applied across every authenticated route —
 * distinct from DemoTransactionRateLimitFilter's narrower, stricter cap on
 * transaction creation specifically.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GeneralRateLimitFilter implements GlobalFilter, Ordered {

    private final ReactiveRedisTemplate<String, String> gatewayRateLimitRedisTemplate;

    @Value("${app.rate-limit.general-requests-per-minute:120}")
    private int limitPerMinute;

    private static final List<String> EXCLUDED_PATH_PREFIXES = List.of(
            "/auth/login",
            "/actuator/health",
            "/swagger-ui",
            "/api-docs",
            "/internal/"
    );

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, @NonNull GatewayFilterChain chain) {
        String path = exchange.getRequest().getPath().value();

        if (isExcludedPath(path)) {
            return chain.filter(exchange);
        }

        String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");
        if (userId == null) {
            // Shouldn't happen post-JwtAuthFilter for any non-excluded path,
            // but fail open rather than blocking a request we can't key.
            return chain.filter(exchange);
        }

        String minuteBucket = Instant.now().truncatedTo(ChronoUnit.MINUTES).toString();
        String key = "ratelimit:general:" + userId + ":" + minuteBucket;

        return gatewayRateLimitRedisTemplate.opsForValue().increment(key)
                .flatMap(count -> {
                    Mono<Boolean> expireIfFirst = count == 1
                            ? gatewayRateLimitRedisTemplate.expire(key, Duration.ofMinutes(1))
                            : Mono.just(true);

                    if (count > limitPerMinute) {
                        log.info("General rate limit exceeded: userId={}, path={}, count={}", userId, path, count);
                        return expireIfFirst.then(rejectWithLimitExceeded(exchange));
                    }

                    return expireIfFirst.then(chain.filter(exchange));
                });
    }

    private boolean isExcludedPath(String path) {
        return EXCLUDED_PATH_PREFIXES.stream().anyMatch(path::startsWith);
    }

    private Mono<Void> rejectWithLimitExceeded(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        byte[] body = ("{\"detail\":\"Too many requests. Please slow down and try again shortly.\"}").getBytes();
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body);

        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return 2; // After JwtAuthFilter (-1), UserPermissionFilter (0), and
        // DemoTransactionRateLimitFilter (1) — no point rate-limiting
        // a request that's already been rejected by an earlier filter
    }
}