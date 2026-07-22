package com.codearcheology.query.kafka;

import com.codearcheology.query.dto.QueryResponse;
import com.codearcheology.query.manager.QuerySessionManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * Kafka consumer that receives processed query responses and delivers them
 * to the correct SSE session.
 *
 * <p>B2.4 behaviour:
 * <ul>
 *   <li>SUCCESS: pushes the AI answer into the SSE sink, writes to Redis (30-day TTL),
 *       and completes the session</li>
 *   <li>ERROR: pushes the error message into the SSE sink and completes the session
 *       (no Redis write on errors)</li>
 * </ul>
 */
@Service
@Slf4j
public class ResponseConsumer {

    private final QuerySessionManager sessionManager;
    private final RedisTemplate<String, Object> redisTemplate;

    /** Redis query cache TTL: 30 days. */
    private static final long CACHE_TTL_DAYS = 30;

    public ResponseConsumer(QuerySessionManager sessionManager,
                            RedisTemplate<String, Object> redisTemplate) {
        this.sessionManager = sessionManager;
        this.redisTemplate = redisTemplate;
    }

    @KafkaListener(
            topics  = "${kafka.topic.query-responses}",
            groupId = "${spring.kafka.consumer.group-id}"
    )
    public void consume(QueryResponse response) {
        log.info("Received QueryResponse for sessionId={}, status={}",
                response.getSessionId(), response.getStatus());

        if ("SUCCESS".equals(response.getStatus())) {
            // Push AI answer into SSE stream
            sessionManager.pushToSession(response.getSessionId(), response.getResponse());

            // Write to Redis query cache (30-day TTL)
            if (response.getCacheKey() != null) {
                redisTemplate.opsForValue().set(
                        response.getCacheKey(),
                        response.getResponse(),
                        CACHE_TTL_DAYS,
                        TimeUnit.DAYS
                );
                log.info("Cached response for sessionId={}, key={}",
                        response.getSessionId(), response.getCacheKey());
            }

            // Complete the SSE session
            sessionManager.completeSession(response.getSessionId());

        } else {
            // ERROR — push error message and complete
            String errorMsg = response.getErrorMessage() != null
                    ? response.getErrorMessage()
                    : "An error occurred processing your query.";
            sessionManager.pushToSession(response.getSessionId(), errorMsg);
            sessionManager.completeSession(response.getSessionId());
        }
    }
}
