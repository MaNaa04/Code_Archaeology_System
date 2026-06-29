package com.codearcheology.query.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class Choice {

    @JsonProperty("index")
    private int index;

    /**
     * The AI's response message for this choice.
     * choices.get(0).getMessage().getContent() is the primary text result.
     */
    @JsonProperty("message")
    private Message message;

    /**
     * "stop"   — response completed normally
     * "length" — response was truncated by max_tokens limit
     */
    @JsonProperty("finish_reason")
    private String finishReason;
}
