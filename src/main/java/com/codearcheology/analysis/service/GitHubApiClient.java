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
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.ZonedDateTime;
import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class GitHubApiClient {

    private final WebClient githubWebClient;

    @Value("${github.api.url:https://api.github.com}")
    private String githubApiBaseUrl;

    /**
     * Internal record to hold a page of results and the URL for the next page.
     */
    private record Page<T>(List<T> items, String nextUrl) {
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
     * Core reactive pagination loop. Fetches the initial page, then uses expand()
     * to recursively fetch subsequent pages as long as a nextUrl exists.
     */
    private <T> Flux<T> fetchPaginated(String initialUrl, Class<T> responseType) {
        return fetchPage(initialUrl, responseType)
                .expand(page -> {
                    if (page.nextUrl() == null) {
                        return Mono.empty(); // Stop fetching when no "next" link is present
                    }
                    return fetchPage(page.nextUrl(), responseType);
                })
                .flatMapIterable(Page::items);
    }

    /**
     * Fetches a single page and parses the Link header to find the next page URL.
     */
    private <T> Mono<Page<T>> fetchPage(String url, Class<T> responseType) {
        return githubWebClient.get()
                .uri(url)
                .exchangeToMono(response -> {
                    if (response.statusCode().isError()) {
                        return response.createException().flatMap(Mono::error);
                    }

                    String linkHeader = response.headers().asHttpHeaders().getFirst(HttpHeaders.LINK);
                    String nextUrl = extractNextUrl(linkHeader);

                    return response.bodyToFlux(responseType)
                            .collectList()
                            .map(items -> new Page<>(items, nextUrl));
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
}