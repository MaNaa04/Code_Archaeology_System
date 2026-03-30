package com.codearcheology.analysis.service;

import com.codearcheology.analysis.dto.GitHubCommitDto;
import com.codearcheology.analysis.dto.GitHubIssueDto;
import com.codearcheology.analysis.dto.GitHubPullRequestDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.io.IOException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@Service
@Slf4j
@RequiredArgsConstructor
public class GitHubApiClient {

    private final WebClient githubWebClient;
    private static final int MAX_RATE_LIMIT_RETRIES = 5;
    private static final String RATE_LIMIT_REMAINING = "X-RateLimit-Remaining";
    private static final String RATE_LIMIT_RESET = "X-RateLimit-Reset";

    // Retry configuration for transient errors (5xx, rate-limit, network errors)
    private static final int MAX_RETRIES = 5;
    private static final Duration INITIAL_BACKOFF = Duration.ofSeconds(2);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(60);


    @Value("${github.api.url:https://api.github.com}")
    private String githubApiBaseUrl;

    /**
     * Internal record to hold a page of results, the URL for the next page, and page number.
     */
    private record Page<T>(List<T> items, String nextUrl, int pageNumber) {
    }

    public Flux<GitHubPullRequestDto> fetchPullRequestsForRepo(String owner, String repo) {
        log.info("Fetching all PRs for {}/{}", owner, repo);
        String initialUrl = String.format("/repos/%s/%s/pulls?state=all&per_page=100", owner, repo);

        return fetchPaginated(initialUrl, GitHubPullRequestDto.class)
                .doOnError(e -> log.error("Failed to fetch PRs for {}/{}: {}", owner, repo, e.getMessage()));
    }

    public Flux<GitHubIssueDto> fetchIssuesForRepo(String owner, String repo) {
        log.info("Fetching all Issues for {}/{}", owner, repo);
        String initialUrl = String.format("/repos/%s/%s/issues?state=all&per_page=100", owner, repo);

        return fetchPaginated(initialUrl, GitHubIssueDto.class)
                // GitHub returns PRs in the issues endpoint. Filter them out!
                .filter(issue -> issue.getPullRequest() == null)
                .doOnError(e -> log.error("Error fetching Issues for {}/{}: {}", owner, repo, e.getMessage()));
    }

    /**
     * Fetches only issues updated after {@code sinceIsoTimestamp} (ISO-8601).
     * GitHub's /issues endpoint natively supports the {@code since} query param,
     * so we push the filtering entirely to the API — no extra pages fetched.
     */
    public Flux<GitHubIssueDto> fetchIssuesSince(String owner, String repo, String sinceIsoTimestamp) {
        log.info("Fetching Issues for {}/{} updated since {}", owner, repo, sinceIsoTimestamp);
        String initialUrl = String.format(
                "/repos/%s/%s/issues?state=all&per_page=100&since=%s",
                owner, repo, sinceIsoTimestamp);

        return fetchPaginated(initialUrl, GitHubIssueDto.class)
                .filter(issue -> issue.getPullRequest() == null)
                .doOnError(e -> log.error("Error fetching Issues since {} for {}/{}: {}",
                        sinceIsoTimestamp, owner, repo, e.getMessage()));
    }

    /**
     * Fetches PRs updated after {@code sinceTime}.
     * <p>
     * GitHub's /pulls endpoint has <em>no</em> {@code since} parameter, so we:
     * <ol>
     * <li>Request pages sorted by {@code updated_at} descending (most recent
     * first).</li>
     * <li>Use {@code takeWhile} to short-circuit the stream the instant we hit a PR
     * whose {@code updated_at} is on or before {@code sinceTime}.</li>
     * </ol>
     * This avoids fetching the entire PR history on every refresh cycle.
     */
    public Flux<GitHubPullRequestDto> fetchPullRequestsSince(String owner, String repo, ZonedDateTime sinceTime) {
        log.info("Fetching PRs for {}/{} updated since {}", owner, repo, sinceTime);
        String initialUrl = String.format(
                "/repos/%s/%s/pulls?state=all&per_page=100&sort=updated&direction=desc",
                owner, repo);

        return fetchPaginated(initialUrl, GitHubPullRequestDto.class)
                .takeWhile(pr -> pr.getUpdatedAt() != null && pr.getUpdatedAt().isAfter(sinceTime))
                .doOnError(e -> log.error("Error fetching PRs since {} for {}/{}: {}",
                        sinceTime, owner, repo, e.getMessage()));
    }

    public Flux<GitHubCommitDto> fetchPRCommits(String owner, String repo, int prNumber) {
        log.info("Fetching all commits for PR #{} in {}/{}", prNumber, owner, repo);
        String initialUrl = String.format("/repos/%s/%s/pulls/%d/commits?per_page=100", owner, repo, prNumber);

        return fetchPaginated(initialUrl, GitHubCommitDto.class)
                .doOnError(e -> log.error("Error fetching commits for PR #{} in {}/{}: {}", prNumber, owner, repo,
                        e.getMessage()));
    }

    /**
     * Core reactive pagination loop with page-level checkpointing.
     * Uses expand() to recursively fetch subsequent pages as long as a nextUrl exists.
     * Tracks last successfully processed page so retries resume from the failed page.
     */
    private <T> Flux<T> fetchPaginated(String initialUrl, Class<T> responseType) {
        AtomicInteger lastSavedPage = new AtomicInteger(0);
        String context = extractContextFromUrl(initialUrl);

        return fetchPageWithRetry(initialUrl, responseType, 1, context)
                .expand(page -> {
                    if (page.nextUrl() == null) {
                        return Mono.empty(); // Stop fetching when no "next" link is present
                    }
                    return fetchPageWithRetry(page.nextUrl(), responseType, page.pageNumber() + 1, context);
                })
                .doOnNext(page -> {
                    lastSavedPage.set(page.pageNumber());
                    log.debug("Successfully processed page {} for {}", page.pageNumber(), context);
                })
                .flatMapIterable(Page::items);
    }

    /**
     * Extracts a human-readable context string from URL for logging purposes.
     */
    private String extractContextFromUrl(String url) {
        // Extract meaningful context from URL for logging
        if (url.contains("/pulls")) {
            if (url.contains("/commits")) {
                return "PR commits";
            }
            return "PRs";
        } else if (url.contains("/issues")) {
            return "Issues";
        }
        return "GitHub API";
    }

    /**
     * Fetches a single page with retry logic for transient errors.
     */
    private <T> Mono<Page<T>> fetchPageWithRetry(String url, Class<T> responseType, int pageNumber, String context) {
        String pageContext = String.format("%s page=%d", context, pageNumber);
        return withRetry(fetchPage(url, responseType, pageNumber), pageContext);
    }

    /**
     * Fetches a single page and parses the Link header to find the next page URL.
     * Rate limit handling is done here, but transient errors (5xx) are propagated
     * and handled by the withRetry wrapper.
     */
    private <T> Mono<Page<T>> fetchPage(String url, Class<T> responseType, int pageNumber) {
        return githubWebClient.get()
                .uri(url)
                .exchangeToMono(response -> {
                    HttpHeaders headers = response.headers().asHttpHeaders();
                    int statusCode = response.statusCode().value();

                    // Handle rate limit (403/429) - extract delay info for retry logic
                    if (statusCode == 403 || statusCode == 429) {
                        return handleRateLimitAndRetry(response, headers, url);
                    }

                    // Propagate server errors (5xx) and other client errors - withRetry will handle
                    if (response.statusCode().isError()) {
                        return response.createException().flatMap(Mono::error);
                    }

                    String linkHeader = headers.getFirst(HttpHeaders.LINK);
                    String nextUrl = extractNextUrl(linkHeader);

                    return response.bodyToFlux(responseType)
                            .collectList()
                            .map(items -> new Page<>(items, nextUrl, pageNumber));
                });
    }

    /**
     * Handles GitHub rate limit responses (403/429).
     * Extracts reset time from headers and waits before signaling for retry.
     */
    private <T> Mono<Page<T>> handleRateLimitAndRetry(
            org.springframework.web.reactive.function.client.ClientResponse response,
            HttpHeaders headers,
            String url) {

        String remaining = headers.getFirst(RATE_LIMIT_REMAINING);
        String reset = headers.getFirst(RATE_LIMIT_RESET);

        // Consume the response body to avoid leaks
        return response.bodyToMono(String.class)
                .flatMap(body -> {
                    if (remaining != null && reset != null) {
                        try {
                            long resetEpochSeconds = Long.parseLong(reset);
                            long delayMs = Math.max(0, (resetEpochSeconds * 1000L) - System.currentTimeMillis()) + 1000L;
                            log.warn("[GitHubApiClient] Rate limit hit (remaining={}). Will wait ~{} seconds before retry for: {}",
                                    remaining, delayMs / 1000, url);

                            // Signal error so withRetry can handle - it will apply the backoff
                            return Mono.delay(Duration.ofMillis(delayMs))
                                    .then(Mono.error(new WebClientResponseException(
                                            response.statusCode().value(),
                                            "Rate limit exceeded - retrying after delay",
                                            headers,
                                            body.getBytes(),
                                            null)));
                        } catch (NumberFormatException ex) {
                            log.warn("[GitHubApiClient] Invalid X-RateLimit-Reset header: {}", reset);
                        }
                    }
                    return response.createException().flatMap(Mono::error);
                });
    }

    /**
     * Parses the standard GitHub API Link header format:
     * <https://api.github.com/repositories/123/pulls?page=2>; rel="next", <...>;
     * rel="last"
     */
    private String extractNextUrl(String linkHeader) {
        if (linkHeader == null || linkHeader.isBlank()) {
            return null;
        }

        String[] links = linkHeader.split(",");
        for (String link : links) {
            if (link.contains("rel=\"next\"")) {
                int start = link.indexOf('<');
                int end = link.indexOf('>');
                if (start >= 0 && end > start) {
                    String nextUrl = link.substring(start + 1, end).trim();
                    // GitHub's Link header always contains a full absolute URL.
                    // Strip the base URL prefix so WebClient treats it as a relative path,
                    // preventing it from being prepended with the base URL a second time.
                    if (nextUrl.startsWith(githubApiBaseUrl)) {
                        nextUrl = nextUrl.substring(githubApiBaseUrl.length());
                    }
                    log.debug("Next page URL resolved to: {}", nextUrl);
                    return nextUrl;
                }
            }
        }
        return null;
    }

    /**
     * Wraps a Mono with retry logic for transient errors.
     * Handles:
     * - Rate limit errors (403/429) with exponential backoff
     * - Transient server errors (500, 502, 503, 504) with exponential backoff
     * - Network-level errors (IOException) with exponential backoff
     *
     * @param source  The Mono to wrap with retry logic
     * @param context A descriptive string for logging (e.g., "PRs page=87")
     * @return Mono with retry behavior applied
     */
    private <T> Mono<T> withRetry(Mono<T> source, String context) {
        return source.retryWhen(
                Retry.backoff(MAX_RETRIES, INITIAL_BACKOFF)
                        .maxBackoff(MAX_BACKOFF)
                        .jitter(0.3)
                        .filter(throwable -> {
                            if (throwable instanceof WebClientResponseException ex) {
                                int status = ex.getStatusCode().value();

                                // Retry on rate-limit (403 / 429)
                                if (status == 403 || status == 429) {
                                    log.warn("[GitHubApiClient] Rate limit {} on {} — will retry", status, context);
                                    return true;
                                }

                                // Retry on transient server errors: 500, 502, 503, 504
                                if (status == 500 || status == 502 || status == 503 || status == 504) {
                                    log.warn("[GitHubApiClient] Transient {} on {} — will retry", status, context);
                                    return true;
                                }

                                // 4xx (except 403/429 above) — don't retry, fail fast
                                log.error("[GitHubApiClient] Non-retryable {} error on {}", status, context);
                                return false;
                            }

                            // Network-level errors (timeout, connection refused) — retry
                            if (throwable instanceof IOException) {
                                log.warn("[GitHubApiClient] Network error on {} — will retry: {}",
                                        context, throwable.getMessage());
                                return true;
                            }

                            // WebClientRequestException wraps IOException for connection errors BEFORE response
                            if (throwable instanceof WebClientRequestException req) {
                                if (req.getCause() instanceof IOException) {
                                    log.warn("[GitHubApiClient] Network error on {} — will retry: {}",
                                            context, req.getMessage());
                                    return true;
                                }
                            }

                            // Unknown errors — don't retry
                            log.error("[GitHubApiClient] Unknown error on {} — not retrying: {}",
                                    context, throwable.getClass().getName());
                            return false;
                        })
                        .doBeforeRetry(signal ->
                                log.warn("[GitHubApiClient] Retry #{} for {} after: {}",
                                        signal.totalRetries() + 1, context, signal.failure().getMessage())
                        )
                        .onRetryExhaustedThrow((spec, signal) -> {
                            log.error("[GitHubApiClient] Exhausted {} retries for {}", MAX_RETRIES, context);
                            return new RuntimeException("Retry exhausted for " + context, signal.failure());
                        })
        );
    }
}