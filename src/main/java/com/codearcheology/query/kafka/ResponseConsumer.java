package com.codearcheology.query.kafka;

import com.codearcheology.query.dto.QueryResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

/**
 * Kafka consumer that receives processed query responses.
 *
 * <p>Current behaviour (B2.3): logs the response at INFO level.
 *
 * <p>Future hook (B2.4): will route to QuerySessionManager sink by sessionId
 * to push the answer through SSE to the user's browser. That wiring is an
 * <strong>addition</strong>, not a rewrite of this class.
 */
@Service
@Slf4j
public class ResponseConsumer {

    @KafkaListener(
            topics  = "${kafka.topic.query-responses}",
            groupId = "${spring.kafka.consumer.group-id}"
    )
    public void consume(QueryResponse response) {
        log.info("Received QueryResponse for sessionId={}, status={}",
                response.getSessionId(), response.getStatus());

        // TODO B2.4: route to QuerySessionManager sink by sessionId
        // sinkManager.getSink(response.getSessionId()).tryEmitNext(response.getResponse());
    }
}
