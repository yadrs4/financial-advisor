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
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Caps how many transaction-creation requests a DEMO_USER account can make
 * per hour. Both /api/transactions and /api/transactions/import trigger a
 * real Claude categorization call downstream, so both are counted against
 * the same limit. Scoped to DEMO_USER only — VIEW_ONLY can't reach these
 * endpoints at all (blocked by UserPermissionFilter), and PREMIUM_USER is
 * unrestricted.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DemoTransactionRateLimitFilter implements GlobalFilter, Ordered {

    private final ReactiveRedisTemplate<String, String> gatewayRateLimitRedisTemplate;

    @Value("${app.rate-limit.demo-transactions-per-hour:20}")
    private int limitPerHour;

    private static final String CREATE_PATH = "/api/transactions";
    private static final String IMPORT_PATH = "/api/transactions/import";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, @NonNull GatewayFilterChain chain) {
        HttpMethod method = exchange.getRequest().getMethod();
        String path = exchange.getRequest().getPath().value();

        boolean isTransactionCreate = method == HttpMethod.POST
                && (path.equals(CREATE_PATH) || path.equals(IMPORT_PATH));

        if (!isTransactionCreate) {
            return chain.filter(exchange);
        }

        String userType = exchange.getRequest().getHeaders().getFirst("X-User-Type");
        if (!"DEMO_USER".equals(userType)) {
            return chain.filter(exchange);
        }

        String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");
        if (userId == null) {
            return chain.filter(exchange); // shouldn't happen post-JwtAuthFilter, fail open
        }

        String hourBucket = Instant.now().truncatedTo(ChronoUnit.HOURS).toString();
        String key = "ratelimit:demo-tx:" + userId + ":" + hourBucket;

        return gatewayRateLimitRedisTemplate.opsForValue().increment(key)
                .flatMap(count -> {
                    Mono<Boolean> expireIfFirst = count == 1
                            ? gatewayRateLimitRedisTemplate.expire(key, Duration.ofHours(1))
                            : Mono.just(true);

                    if (count > limitPerHour) {
                        log.info("Demo transaction rate limit exceeded: userId={}, count={}", userId, count);
                        return expireIfFirst.then(rejectWithLimitExceeded(exchange));
                    }

                    return expireIfFirst.then(chain.filter(exchange));
                });
    }

    private Mono<Void> rejectWithLimitExceeded(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        byte[] body = ("{\"detail\":\"Demo accounts are limited to "
                + limitPerHour
                + " transaction submissions per hour. Try again later.\"}").getBytes();

        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return 1; // After JwtAuthFilter (-1) and UserPermissionFilter (0) —
        // no point rate-limiting a request that's already forbidden
    }
}