package com.financialadvisor.gateway.filter;

import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
@Profile("prod")
public class OriginVerifyFilter implements GlobalFilter, Ordered {

    @Value("${cloudfront.origin-secret:}")
    private String expectedSecret;

    @Override
    public Mono<Void>  filter( ServerWebExchange exchange, @NonNull GatewayFilterChain chain) {
        String actuatorPath = exchange.getRequest().getURI().getPath();

        // Allow health checks through without the header, so ECS/ALB
        // target group health checks (which hit the ALB directly, not
        // via CloudFront) keep working.
        if (actuatorPath.startsWith("/actuator/health")) {
            return chain.filter(exchange);
        }

        String provided = exchange.getRequest().getHeaders().getFirst("X-Origin-Verify");
        if (expectedSecret.isBlank() || provided == null || !provided.equals(expectedSecret)) {
            exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
            return exchange.getResponse().setComplete();
        }

        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return -100; // run early, before routing
    }
}