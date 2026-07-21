package com.financialadvisor.gateway.filter;

import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;

/**
 * Enforces per-userType action restrictions at the gateway — the single
 * point of authorization for all mutating requests, so no downstream
 * service (transaction/budget/alert-service) needs its own userType checks.

 * VIEW_ONLY   — every mutating request (POST/PUT/DELETE/PATCH) is blocked.
 *               Reads pass through unconditionally.
 * DEMO_USER   — can create (transactions, budget goals) but not delete
 *               transactions, edit/delete budget goals, or save alert
 *               preferences. Enforced via an explicit denylist below —
 *               any new mutating endpoint defaults to ALLOWED for demo
 *               users unless added here, so update this list when adding
 *               new write endpoints that should be premium-only.
 * PREMIUM_USER   — unrestricted.
 */
@Slf4j
@Component
public class UserPermissionFilter implements GlobalFilter, Ordered {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final Set<HttpMethod> MUTATING_METHODS =
            Set.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.PATCH);

    @Value("${app.ops.bypass-enabled:false}")
    private boolean opsBypassEnabled;

    @Value("${app.ops.bypass-key:}")
    private String opsBypassKey;

    private record Rule(HttpMethod method, String pathPattern) {
        boolean matches(HttpMethod requestMethod, String requestPath) {
            return method == requestMethod && PATH_MATCHER.match(pathPattern, requestPath);
        }
    }

    // DEMO_USER is forbidden from exactly these — everything else mutating
    // (e.g. POST /api/transactions, POST /api/transactions/import,
    // POST /api/budgets) is implicitly allowed.
    private static final List<Rule> DEMO_FORBIDDEN_RULES = List.of(
            new Rule(HttpMethod.DELETE, "/api/transactions/**"),
            new Rule(HttpMethod.PUT, "/api/budgets/**"),
            new Rule(HttpMethod.DELETE, "/api/budgets/**"),
            new Rule(HttpMethod.PUT, "/api/alerts/preferences")
    );

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, @NonNull GatewayFilterChain chain) {
        HttpMethod method = exchange.getRequest().getMethod();

        // Reads are always allowed, regardless of userType.
        if (!MUTATING_METHODS.contains(method)) {
            return chain.filter(exchange);
        }

        String userType = exchange.getRequest().getHeaders().getFirst("X-User-Type");
        String path = exchange.getRequest().getPath().value();

        if (userType == null) {
            // No X-User-Type header — request never passed through JwtAuthFilter's
            // authenticated path (e.g. public paths). Nothing to enforce here.
            return chain.filter(exchange);
        }

        if (path.startsWith("/api/plaid/") && !"PREMIUM_USER".equals(userType)) {
            return forbid(exchange, method, path, "Bank connection is available on PREMIUM accounts only.");
        }

        if (isOpsBypass(exchange)) {
            log.warn("OPS BYPASS: userType={} restriction skipped for {} {} — flag + key both matched",
                    userType, method, path);
            return chain.filter(exchange); // skip both blocks below entirely
        }


        if ("VIEW_ONLY".equals(userType)) {
            return forbid(exchange, method, path, "View-only accounts cannot make changes.");
        }

        if ("DEMO_USER".equals(userType)) {
            boolean isForbidden = DEMO_FORBIDDEN_RULES.stream()
                    .anyMatch(rule -> rule.matches(method, path));
            if (isForbidden) {
                return forbid(exchange, method, path,
                        "Demo accounts cannot perform this action. Upgrade to a PREMIUM account to unlock it.");
            }
        }



        // PREMIUM_USER, or DEMO_USER on an allowed action — pass through.
        return chain.filter(exchange);
    }

    private Mono<Void> forbid(ServerWebExchange exchange, HttpMethod method, String path, String message) {
        log.info("Blocked by userType policy: method={}, path={}", method, path);

        exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        byte[] body = ("{\"detail\":\"" + message + "\"}").getBytes();
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body);

        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return 0; // Runs after JwtAuthFilter (-1), so X-User-Id/X-User-Type are already set
    }

    private boolean isOpsBypass(ServerWebExchange exchange) {
        if (!opsBypassEnabled || opsBypassKey.isBlank()) {
            return false;
        }
        String provided = exchange.getRequest().getHeaders().getFirst("X-Ops-Bypass-Key");
        return provided != null && MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8), opsBypassKey.getBytes(StandardCharsets.UTF_8));
    }
}