package com.codearcheology.query.manager;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Sinks;

import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of active SSE sessions.
 *
 * <p>Each session is identified by a UUID {@code sessionId} and backed by a
 * {@link Sinks.Many} that streams messages to a single SSE subscriber.
 *
 * <p>Lifecycle:
 * <ol>
 *   <li>{@link com.codearcheology.query.controller.ChatController} creates a session on request arrival</li>
 *   <li>{@link com.codearcheology.query.kafka.ResponseConsumer} pushes the AI answer and completes it</li>
 * </ol>
 *
 * <p>Thread safety: {@code ConcurrentHashMap} — Kafka consumer threads write,
 * the WebFlux thread reads. No external synchronization needed.
 */
@Component
@Slf4j
public class QuerySessionManager {

    private final ConcurrentHashMap<String, Sinks.Many<String>> sessions = new ConcurrentHashMap<>();

    /**
     * Creates a new SSE session and registers its sink.
     *
     * @param sessionId unique session identifier (UUID)
     * @return the sink to emit SSE events into
     */
    public Sinks.Many<String> createSession(String sessionId) {
        Sinks.Many<String> sink = Sinks.many().unicast().onBackpressureBuffer();
        sessions.put(sessionId, sink);
        log.info("Session created: {}", sessionId);
        return sink;
    }

    /**
     * Pushes a message into the SSE stream for the given session.
     *
     * @param sessionId the session to push to
     * @param message the text to send as an SSE event
     */
    public void pushToSession(String sessionId, String message) {
        Sinks.Many<String> sink = sessions.get(sessionId);
        if (sink != null) {
            sink.tryEmitNext(message);
        } else {
            log.warn("No session found for sessionId={}", sessionId);
        }
    }

    /**
     * Completes the SSE stream and removes the session from the registry.
     *
     * @param sessionId the session to complete
     */
    public void completeSession(String sessionId) {
        Sinks.Many<String> sink = sessions.remove(sessionId);
        if (sink != null) {
            sink.tryEmitComplete();
            log.info("Session completed and removed: {}", sessionId);
        }
    }
}
