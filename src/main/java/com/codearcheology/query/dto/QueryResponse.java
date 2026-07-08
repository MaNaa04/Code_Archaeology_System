package com.codearcheology.query.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Kafka message contract for query pipeline responses.
 *
 * <p>Published to {@code query.responses} by {@code ResponseProducer}
 * after {@code QueryConsumer} finishes processing a request.
 *
 * <p>Must be Jackson-serializable with no custom ObjectMapper configuration.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QueryResponse {

    /** Ties this response back to the correct user session (matches QueryRequest.sessionId). */
    private String sessionId;

    /** AI-generated answer from Groq. Null when status = "ERROR". */
    private String response;

    /** "SUCCESS" or "ERROR". */
    private String status;

    /** Human-readable error detail. Non-null only when status = "ERROR". */
    private String errorMessage;

    /** Epoch millis at response creation time. */
    private long timestamp;

    /** Pre-computed Redis cache key, copied from QueryRequest by QueryConsumer. */
    private String cacheKey;
}
