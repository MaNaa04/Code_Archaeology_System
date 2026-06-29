package com.codearcheology.query.client;

import com.codearcheology.query.dto.GroqRequest;
import com.codearcheology.query.dto.GroqResponse;
import com.codearcheology.query.dto.Message;
import com.codearcheology.shared.exception.GroqApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * HTTP client for the Groq inference API.
 *
 * <p>Responsibilities: build request, POST to Groq, deserialize response,
 * extract text content, map errors to {@link GroqApiException}.
 *
 * <p>This class has exactly one job. It does NOT assemble prompts, does NOT
 * call ContextBuilderService, and does NOT touch Kafka. Those concerns live
 * in {@link com.codearcheology.query.service.PromptAssemblyService}.
 *
 * <p>IMPORTANT: {@code sendPrompt} returns {@code Mono<String>} — it does NOT
 * call {@code .block()} internally. The caller decides whether to block (tests)
 * or chain reactively (Kafka consumer, SSE controller).
 */
@Service
@Slf4j
public class GroqApiClient {

    private final WebClient groqWebClient;

    @Value("${groq.api.model}")
    private String model;

    /**
     * @param groqWebClient the Groq-specific WebClient — @Qualifier is MANDATORY.
     *                      Without it, Spring injects githubWebClient and all
     *                      requests silently hit the GitHub API instead of Groq.
     */
    public GroqApiClient(@Qualifier("groqWebClient") WebClient groqWebClient) {
        this.groqWebClient = groqWebClient;
    }

    /**
     * Sends a list of chat messages to Groq and returns the AI's text response.
     *
     * @param messages the conversation turns to send. At minimum one Message
     *                 with role="user". Optionally prepend a role="system" message.
     * @return {@code Mono<String>} that resolves to the text content of
     *         {@code choices[0].message.content}. Never returns an empty Mono
     *         on success — errors propagate as {@link GroqApiException}.
     */
    public Mono<String> sendPrompt(List<Message> messages) {
        GroqRequest request = GroqRequest.builder()
                .model(model)
                .messages(messages)
                .temperature(0.2)
                .maxTokens(1024)
                .stream(false)
                .build();

        log.debug("[GroqApiClient] Sending {} message(s) to model={}", messages.size(), model);

        return groqWebClient
                .post()
                .uri("/")  // baseUrl already points to the full completions endpoint
                .bodyValue(request)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, response ->
                        response.bodyToMono(String.class)
                                .flatMap(body -> {
                                    int code = response.statusCode().value();
                                    log.error("[GroqApiClient] Client error {}: {}", code, body);
                                    return Mono.error(new GroqApiException(
                                            "Groq API client error " + code + ": " + body, code));
                                })
                )
                .onStatus(HttpStatusCode::is5xxServerError, response ->
                        response.bodyToMono(String.class)
                                .flatMap(body -> {
                                    int code = response.statusCode().value();
                                    log.error("[GroqApiClient] Server error {}: {}", code, body);
                                    return Mono.error(new GroqApiException(
                                            "Groq API server error " + code + ": " + body, code));
                                })
                )
                .bodyToMono(GroqResponse.class)
                .map(response -> {
                    if (response.getChoices() == null || response.getChoices().isEmpty()) {
                        throw new GroqApiException("Groq returned empty choices list", 200);
                    }
                    String content = response.getChoices().get(0).getMessage().getContent();
                    log.debug("[GroqApiClient] Response received, id={}, content_length={}",
                            response.getId(), content != null ? content.length() : 0);
                    return content;
                })
                .onErrorMap(WebClientResponseException.class, ex -> {
                    log.error("[GroqApiClient] WebClient error: status={}, body={}",
                            ex.getStatusCode(), ex.getResponseBodyAsString());
                    return new GroqApiException(
                            "Groq request failed: " + ex.getMessage(), ex.getStatusCode().value());
                });
    }
}
