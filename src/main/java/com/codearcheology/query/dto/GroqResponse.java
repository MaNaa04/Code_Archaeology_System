package com.codearcheology.query.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Top-level response envelope from the Groq API.
 * usage field is intentionally omitted — add when cost tracking is needed (post B2.1).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class GroqResponse {

    /** Unique ID for this response — useful for logging and tracing. */
    @JsonProperty("id")
    private String id;

    /**
     * The AI's generated responses. Always a list even for single responses.
     * Access the primary text via: choices.get(0).getMessage().getContent()
     */
    @JsonProperty("choices")
    private List<Choice> choices;
}
