package com.codearcheology.query.controller;

import com.codearcheology.query.dto.QueryRequest;
import com.codearcheology.query.kafka.QueryProducer;
import com.codearcheology.query.manager.QuerySessionManager;
import com.codearcheology.query.util.HashUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.UUID;

/**
 * SSE streaming endpoint for the Code Archaeology AI query pipeline.
 *
 * <p>This is the client-facing entry point. The user POSTs a query and receives
 * a real-time SSE stream with:
 * <ol>
 *   <li>Status messages ("Received query", "Checking cache...", "Processing...")</li>
 *   <li>The AI-generated answer (from cache or Groq via Kafka)</li>
 * </ol>
 *
 * <p>On a cache hit, the Kafka pipeline is never touched — the cached answer
 * is emitted directly into the SSE stream.
 *
 * <p>On a cache miss, the request is published to Kafka. The SSE stream stays
 * open until {@link com.codearcheology.query.kafka.ResponseConsumer} pushes
 * the AI answer and completes the session.
 */
@RestController
@RequestMapping("/api/chat")
@Slf4j
public class ChatController {

    private final QuerySessionManager sessionManager;
    private final QueryProducer queryProducer;
    private final RedisTemplate<String, Object> redisTemplate;

    public ChatController(QuerySessionManager sessionManager,
                          QueryProducer queryProducer,
                          RedisTemplate<String, Object> redisTemplate) {
        this.sessionManager = sessionManager;
        this.queryProducer = queryProducer;
        this.redisTemplate = redisTemplate;
    }

    /**
     * Accepts a query and streams the AI answer back via SSE.
     *
     * <p>Request body must contain at minimum {@code repositoryId} and
     * {@code userQuestion}. The {@code sessionId} is always generated
     * server-side — any client-supplied value is overwritten.
     *
     * @param request the query containing repositoryId, userQuestion, and optional search hints
     * @return SSE stream of status messages followed by the AI answer
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(@RequestBody QueryRequest request) {

        // 1. Generate and assign sessionId (always server-side)
        String sessionId = UUID.randomUUID().toString();
        request.setSessionId(sessionId);

        log.info("SSE stream opened for repositoryId={}, sessionId={}",
                request.getRepositoryId(), sessionId);

        // 2. Register SSE sink
        Sinks.Many<String> sink = sessionManager.createSession(sessionId);

        // 3. Build Redis cache key
        String cacheKey = "query:" + HashUtil.sha256(
                request.getRepositoryId() + request.getUserQuestion()
        );
        request.setCacheKey(cacheKey);

        // 4. Emit initial status events
        sink.tryEmitNext("Received query");
        sink.tryEmitNext("Checking cache...");

        // 5. Check Redis cache
        Object cached = redisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            log.info("Cache hit for sessionId={}, cacheKey={}", sessionId, cacheKey);
            sink.tryEmitNext((String) cached);
            sessionManager.completeSession(sessionId);
        } else {
            // 6. Cache miss — publish to Kafka
            log.info("Cache miss for sessionId={}, publishing to Kafka", sessionId);
            sink.tryEmitNext("Processing...");
            queryProducer.publish(request);
            // Sink stays open — ResponseConsumer will complete it
        }

        // 7. Wrap sink as SSE Flux
        return sink.asFlux()
                .map(data -> ServerSentEvent.<String>builder()
                        .data(data)
                        .build());
    }
}
