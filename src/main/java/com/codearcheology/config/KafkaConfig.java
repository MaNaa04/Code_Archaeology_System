package com.codearcheology.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Kafka topic declarations for the query pipeline.
 *
 * <p>Defines two topics:
 * <ul>
 *   <li>{@code query.requests} — carries {@link com.codearcheology.query.dto.QueryRequest} messages</li>
 *   <li>{@code query.responses} — carries {@link com.codearcheology.query.dto.QueryResponse} messages</li>
 * </ul>
 *
 * <p>No factory beans are declared here — Spring Boot auto-configures
 * {@code ConsumerFactory} and {@code ProducerFactory} from {@code application.yml}.
 */
@Configuration
public class KafkaConfig {

    @Value("${kafka.topic.query-requests}")
    private String queryRequestsTopic;

    @Value("${kafka.topic.query-responses}")
    private String queryResponsesTopic;

    @Bean
    public NewTopic queryRequestsTopic() {
        return TopicBuilder.name(queryRequestsTopic)
                .partitions(3)
                .replicas(1)
                .build();
    }

    @Bean
    public NewTopic queryResponsesTopic() {
        return TopicBuilder.name(queryResponsesTopic)
                .partitions(3)
                .replicas(1)
                .build();
    }
}
