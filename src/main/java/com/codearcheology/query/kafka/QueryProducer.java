package com.codearcheology.query.kafka;

import com.codearcheology.query.dto.QueryRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes {@link QueryRequest} messages to the {@code query.requests} Kafka topic.
 *
 * <p>This is the entry point into the async AI query pipeline. The SSE controller
 * (B2.4) or any other caller drops a request here; {@code QueryConsumer} picks it up.
 *
 * <p>Message key is {@code repositoryId} — ensures all queries for the same repo
 * land on the same partition, preserving per-repo ordering.
 */
@Service
@Slf4j
public class QueryProducer {

    private final KafkaTemplate<String, QueryRequest> kafkaTemplate;

    @Value("${kafka.topic.query-requests}")
    private String topic;

    public QueryProducer(KafkaTemplate<String, QueryRequest> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * Publishes a query request to Kafka for async processing.
     *
     * @param request the query to process — must have repositoryId and sessionId set
     */
    public void publish(QueryRequest request) {
        log.info("Publishing QueryRequest for repositoryId={}, sessionId={}",
                request.getRepositoryId(), request.getSessionId());

        kafkaTemplate.send(topic, request.getRepositoryId().toString(), request);
    }
}
