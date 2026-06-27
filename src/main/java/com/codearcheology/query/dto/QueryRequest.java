package com.codearcheology.query.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Kafka message contract for the query pipeline.
 *
 * <p>This DTO crosses the message bus boundary and must be:
 * <ul>
 *   <li>Jackson-serializable with no special ObjectMapper configuration</li>
 *   <li>Free of devA-internal types (no ContextQuery, no ContextResult)</li>
 *   <li>Free of LocalDateTime or other types requiring custom deserializers</li>
 * </ul>
 *
 * <p>PromptAssemblyService translates this into a ContextQuery internally
 * before calling ContextBuilderService. ContextQuery never crosses this boundary.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QueryRequest {

    /** Repository to run the archaeology query against. Required. */
    private Long repositoryId;

    /** The user's natural language question. Becomes the Groq "user" message. */
    private String userQuestion;

    // --- Search hints (passed through to ContextBuilderService internally) ---

    /** Keyword terms for full-text commit search. */
    private List<String> keywords;

    /** File paths to narrow the commit search scope. */
    private List<String> filePaths;

    /** Code strings for JGit pickaxe search. */
    private List<String> searchStrings;
}
