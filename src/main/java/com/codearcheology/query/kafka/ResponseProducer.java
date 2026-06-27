package com.codearcheology.query.kafka;

import com.codearcheology.query.dto.QueryResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes {@link QueryResponse} messages to the {@code query.responses} Kafka topic.
 *
 * <p>Separated from {@link QueryConsumer} so publishing logic is independently testable.
 *
 * <p>Message key is {@code sessionId} — ensures all responses for the same user session
 * land on the same partition, preserving order for SSE delivery in B2.4.
 */
@Service
@Slf4j
public class ResponseProducer {

    private final KafkaTemplate<String, QueryResponse> kafkaTemplate;

    @Value("${kafka.topic.query-responses}")
    private String topic;

    public ResponseProducer(KafkaTemplate<String, QueryResponse> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * Publishes a query response to Kafka.
     *
     * @param response the AI answer (or error) to deliver — must have sessionId set
     */
    public void publish(QueryResponse response) {
        log.info("Publishing QueryResponse for sessionId={}, status={}",
                response.getSessionId(), response.getStatus());

        kafkaTemplate.send(topic, response.getSessionId(), response);
    }
}
