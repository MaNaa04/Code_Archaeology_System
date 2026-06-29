package com.codearcheology.query.service;

import com.codearcheology.query.dto.QueryRequest;
import reactor.core.publisher.Mono;

/**
 * Translates a {@link QueryRequest} into a Groq prompt, calls
 * {@link com.codearcheology.context.service.ContextBuilderService} and
 * {@link com.codearcheology.repository.service.CommitService#getHotspots(Long)} internally,
 * assembles the {@code List<Message>} (system + user turns), and delegates to
 * {@link com.codearcheology.query.client.GroqApiClient}.
 *
 * <p>Implemented in B2.2. This interface is defined here in B2.1 so that:
 * <ul>
 *   <li>{@link GroqApiClient} is designed with the correct input contract from day one</li>
 *   <li>Kafka (B2.3) and the SSE controller (B2.4) can depend on this interface
 *       without knowing about the implementation</li>
 *   <li>Tests for B2.3+ can mock this interface without a real Groq call</li>
 * </ul>
 */
public interface PromptAssemblyService {

    /**
     * Assembles and executes a full archaeology query end-to-end.
     *
     * @param request the Kafka message contract containing repositoryId,
     *                userQuestion, and search hints. Must not be null.
     * @return {@code Mono<String>} resolving to the Groq-generated natural
     *         language answer. Errors propagate as
     *         {@link com.codearcheology.shared.exception.GroqApiException}.
     */
    Mono<String> assemble(QueryRequest request);
}
