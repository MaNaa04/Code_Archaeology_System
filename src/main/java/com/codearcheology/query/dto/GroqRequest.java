package com.codearcheology.query.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroqRequest {

    @JsonProperty("model")
    private String model;

    @JsonProperty("messages")
    private List<Message> messages;

    /**
     * Controls creativity vs. determinism.
     * 0.2 is intentional for code archaeology — factual answers from evidence,
     * not creative generation. Higher values increase hallucination risk.
     */
    @Builder.Default
    @JsonProperty("temperature")
    private double temperature = 0.2;

    /**
     * Caps response length and controls cost per call.
     * 1024 tokens ≈ ~750 words — sufficient for a structured code archaeology answer.
     */
    @Builder.Default
    @JsonProperty("max_tokens")
    private int maxTokens = 1024;

    /**
     * false for now — synchronous single response.
     * Set to true in B2.3 when SSE streaming is wired in.
     */
    @Builder.Default
    @JsonProperty("stream")
    private boolean stream = false;
}
