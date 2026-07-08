package com.codearcheology.query.kafka;

import com.codearcheology.query.dto.QueryRequest;
import com.codearcheology.query.dto.QueryResponse;
import com.codearcheology.query.service.PromptAssemblyService;
import com.codearcheology.shared.exception.GroqApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

/**
 * Kafka consumer that processes archaeology query requests.
 *
 * <p>Listens on {@code query.requests}, calls {@link PromptAssemblyService#assemble}
 * to get the AI-generated answer, and publishes the result (success or error)
 * to {@code query.responses} via {@link ResponseProducer}.
 *
 * <p>{@code .block()} is safe here — Kafka listeners run on a dedicated thread pool,
 * not Netty's event loop. Exceptions are caught exhaustively so Kafka never retries
 * these messages (the error is forwarded as a QueryResponse with status=ERROR).
 */
@Service
@Slf4j
public class QueryConsumer {

    private final PromptAssemblyService promptAssemblyService;
    private final ResponseProducer responseProducer;

    public QueryConsumer(PromptAssemblyService promptAssemblyService,
                         ResponseProducer responseProducer) {
        this.promptAssemblyService = promptAssemblyService;
        this.responseProducer = responseProducer;
    }

    @KafkaListener(
            topics   = "${kafka.topic.query-requests}",
            groupId  = "${spring.kafka.consumer.group-id}"
    )
    public void consume(QueryRequest request) {
        log.info("Consumed QueryRequest for repositoryId={}, sessionId={}",
                request.getRepositoryId(), request.getSessionId());

        try {
            String answer = promptAssemblyService.assemble(request).block();

            QueryResponse qr = QueryResponse.builder()
                    .sessionId(request.getSessionId())
                    .cacheKey(request.getCacheKey())
                    .response(answer)
                    .status("SUCCESS")
                    .timestamp(System.currentTimeMillis())
                    .build();

            responseProducer.publish(qr);

        } catch (GroqApiException e) {
            log.error("Groq API error for sessionId={}: {}", request.getSessionId(), e.getMessage());
            responseProducer.publish(QueryResponse.builder()
                    .sessionId(request.getSessionId())
                    .status("ERROR")
                    .errorMessage("Groq API error: " + e.getMessage())
                    .timestamp(System.currentTimeMillis())
                    .build());

        } catch (Exception e) {
            log.error("Unexpected error for sessionId={}: {}", request.getSessionId(), e.getMessage(), e);
            responseProducer.publish(QueryResponse.builder()
                    .sessionId(request.getSessionId())
                    .status("ERROR")
                    .errorMessage("Internal error: " + e.getMessage())
                    .timestamp(System.currentTimeMillis())
                    .build());
        }
    }
}
