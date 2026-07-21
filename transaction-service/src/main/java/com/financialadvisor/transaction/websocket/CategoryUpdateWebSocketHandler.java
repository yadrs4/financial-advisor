package com.financialadvisor.transaction.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WebSocket handler for real-time category update notifications.

 * Flow:
 * 1. React opens WS connection to /ws/category-updates
 * 2. categorization-service calls REST endpoint to push update
 * 3. This handler broadcasts to the correct user's session
 * 4. React updates the category badge from "Categorizing..." to "DINING"
 
 * Sessions are stored per userId — each user gets their own sink.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CategoryUpdateWebSocketHandler implements WebSocketHandler {

    private final ObjectMapper objectMapper;

    // One sink per userId — stores live WebSocket sessions
    private final Map<String, Sinks.Many<String>> userSinks = new ConcurrentHashMap<>();


    @Override
    public @NonNull Mono<Void> handle(WebSocketSession session) {
        // Extract userId from session attributes (set by security filter)
        String userId = (String) session.getAttributes().get("userId");

        if (userId == null) {
            log.warn("WebSocket connection rejected — no userId in session attributes");
            return session.close();
        }

        // Create or reuse sink for this user
        Sinks.Many<String> sink = userSinks.computeIfAbsent(
                userId,
                id -> Sinks.many().multicast().onBackpressureBuffer()
        );

        // Real category-update messages
        Flux<WebSocketMessage> dataMessages = sink.asFlux()
                .map(session::textMessage);

        // Heartbeat — WebSocket PING frames every 30s to keep ALB/CloudFront
        // from timing out an idle connection between real category updates.
        // Ping frames don't reach application-level message handlers on the
        // client, so this is invisible to the React frontend's onmessage.
        Flux<WebSocketMessage> heartbeat = Flux.interval(Duration.ofSeconds(30))
                .map(tick -> session.pingMessage(factory -> factory.wrap("ping".getBytes())));

        Flux<WebSocketMessage> outgoing = Flux.merge(dataMessages, heartbeat);

        // Drain inbound frames even though this channel is push-only —
        // WebFlux expects both directions subscribed for the session's
        // reactive lifecycle to behave correctly, especially when proxied.
        Mono<Void> input = session.receive()
                .doOnNext(msg -> log.trace("Ignoring inbound WS message from userId={}: {}", userId, msg.getPayloadAsText()))
                .then();

        Mono<Void> output = session.send(outgoing);

        return Mono.zip(input, output)
                .then()
                .doFinally(signal -> {
                    userSinks.remove(userId);
                    log.info("WebSocket disconnected: userId={}, signal={}", userId, signal);
                });
    }

    /**
     * Push a category update to a specific user's WebSocket session.
     * Called by CategoryUpdateController when categorization-service
     * posts an update.
     */
    public void pushCategoryUpdate(String userId,
                                   UUID transactionId,
                                   String category) {
        Sinks.Many<String> sink = userSinks.get(userId);

        if (sink == null) {
            // User has no active WebSocket session — they'll see
            // the update next time they load the transactions list
            log.debug("No active WebSocket session for userId={} — skipping push", userId);
            return;
        }

        try {
            CategoryUpdateMessage message = CategoryUpdateMessage.builder()
                    .transactionId(transactionId)
                    .category(category)
                    .build();

            String json = objectMapper.writeValueAsString(message);
            Sinks.EmitResult result = sink.tryEmitNext(json);

            if (result.isFailure()) {
                log.warn("Failed to emit WebSocket message: userId={}, result={}",
                        userId, result);
            } else {
                log.info("Pushed category update: userId={}, transactionId={}, category={}",
                        userId, transactionId, category);
            }

        } catch (JsonProcessingException e) {
            log.error("Failed to serialize category update message", e);
        }
    }

    /**
     * Message payload sent to React frontend.
     */
    @lombok.Data
    @lombok.Builder
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class CategoryUpdateMessage {
        private UUID transactionId;
        private String category;
        @Builder.Default
        private String categorizationStatus = "COMPLETED";
    }
}