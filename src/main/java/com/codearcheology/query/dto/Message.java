package com.codearcheology.query.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Message {

    /**
     * Role of the message author.
     * Valid values: "system" (sets AI persona/behaviour), "user" (the prompt),
     * "assistant" (AI's previous turn, unused in v1 single-turn flow).
     */
    private String role;

    /** The text content of this message turn. */
    private String content;
}
