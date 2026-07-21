package com.financialadvisor.gateway.config;

import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.csrf.CookieServerCsrfTokenRepository;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

import java.util.Set;

@Slf4j
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    private static final Set<HttpMethod> CSRF_PROTECTED_METHODS =
            Set.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.PATCH);

    @Value("${app.cookie.secure:true}")
    private boolean cookieSecure;

    @Value("${app.cookie.same-site:None}")
    private String cookieSameSite;

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {

        CookieServerCsrfTokenRepository csrfRepository = getCookieServerCsrfTokenRepository();

        return http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(new ServerCsrfTokenRequestAttributeHandler())
                        .requireCsrfProtectionMatcher(loginExemptMatcher())
                )
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                // Let JwtAuthFilter handle all auth — permit everything here
                .authorizeExchange(auth -> auth.anyExchange().permitAll())
                .build();
    }

    private @NonNull CookieServerCsrfTokenRepository getCookieServerCsrfTokenRepository() {
        CookieServerCsrfTokenRepository csrfRepository = CookieServerCsrfTokenRepository.withHttpOnlyFalse();
        // No setSameSite() exists on this class (a known, declined Spring
        // Security feature request — issue #11913) — the sanctioned
        // workaround is this cookie customizer hook, applying the SAME
        // Secure/SameSite policy already used for fa_token, so the two
        // cookies behave identically cross-origin.
        csrfRepository.setCookieCustomizer(builder -> {
            builder.secure(cookieSecure).sameSite(cookieSameSite);
        });
        return csrfRepository;
    }

    private ServerWebExchangeMatcher loginExemptMatcher() {
        return exchange -> {
            boolean isMutating = CSRF_PROTECTED_METHODS.contains(exchange.getRequest().getMethod());
            boolean isLogin = exchange.getRequest().getPath().value().equals("/auth/login");
            return (isMutating && !isLogin)
                    ? ServerWebExchangeMatcher.MatchResult.match()
                    : ServerWebExchangeMatcher.MatchResult.notMatch();
        };
    }

    /**
     * Spring Security's reactive CSRF support stores the CsrfToken as a
     * lazily-evaluated Mono in exchange attributes and never subscribes
     * to it on its own — CookieServerCsrfTokenRepository only writes the
     * Set-Cookie header when that Mono actually gets subscribed to. This
     * filter forces that subscription right before the response commits,
     * which is the documented workaround (see spring-projects/spring-
     * security#5766) for the cookie otherwise never appearing at all.
     */
    @Bean
    public WebFilter csrfCookieWebFilter() {
        return (exchange, chain) -> {
            exchange.getResponse().beforeCommit(() -> {
                Mono<CsrfToken> csrfToken = exchange.getAttribute(CsrfToken.class.getName());
                return csrfToken != null ? csrfToken.then() : Mono.empty();
            });
            return chain.filter(exchange);
        };
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}