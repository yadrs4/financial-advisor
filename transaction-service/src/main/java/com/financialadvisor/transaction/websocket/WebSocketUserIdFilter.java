package com.financialadvisor.transaction.websocket;

import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Bridges the gateway-injected X-User-Id header into the WebSocket
 * handshake's WebSession attributes. HandshakeWebSocketService's
 * setSessionAttributePredicate copies from ServerWebExchange.getSession()
 * (WebSession) into the resulting WebSocketSession — NOT from
 * exchange.getAttributes(), which is a separate, request-scoped map.
 * This filter must therefore write into the WebSession, not the exchange.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class WebSocketUserIdFilter implements WebFilter {

    private static final String WEBSOCKET_CATEGORY_UPDATES_PATH = "/ws/category-updates";

    @Override
    public @NonNull Mono<Void> filter(ServerWebExchange exchange, @NonNull WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();

        if (!path.equals(WEBSOCKET_CATEGORY_UPDATES_PATH)) {
            return chain.filter(exchange);
        }

        String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");

        if (userId == null) {
            log.warn("WebSocketUserIdFilter: X-User-Id header missing on {}", path);
            return chain.filter(exchange);
        }

        return exchange.getSession()
                .doOnNext(session -> {
                    session.getAttributes().put("userId", userId);
                    log.info("WebSocketUserIdFilter: set WebSession userId attribute={}", userId);
                })
                .then(chain.filter(exchange));
    }
}