package com.codearcheology.shared.exception;

/**
 * Thrown when the Groq API returns an error response or the request fails.
 *
 * <p>Follows the same pattern as {@link ResourceNotFoundException} in this package.
 * The {@link com.codearcheology.shared.exception.GlobalExceptionHandler} will catch
 * this and return an appropriate HTTP 502 response to the caller.
 *
 * <p>Error scenarios that produce this exception:
 * <ul>
 *   <li>401 Unauthorized — invalid or missing API key</li>
 *   <li>429 Too Many Requests — rate limit exceeded</li>
 *   <li>503 Service Unavailable — Groq infrastructure issue</li>
 *   <li>Timeout — response took longer than 60 seconds</li>
 * </ul>
 */
public class GroqApiException extends RuntimeException {

    private final int statusCode;

    public GroqApiException(String message, int statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }
}
