//use that WebClient config  to start fetching data asynchronously.
package com.codearcheology.analysis.service;

import com.codearcheology.analysis.dto.GitHubCommitDto;
import com.codearcheology.analysis.dto.GitHubIssueDto;
import com.codearcheology.analysis.dto.GitHubPullRequestDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;





@Service
@Slf4j
@RequiredArgsConstructor
public class GitHubApiClient {

    private final WebClient githubWebClient;

    /**
     * Fetches raw JSON string of Pull Requests.
     * We return Mono<String> for now to verify the connection,
     * later we will map this to a DTO (e.g., Mono<List<PullRequestDto>>). .. Done now .
     */
    public Flux<GitHubPullRequestDto> fetchPullRequestsForRepo(String owner, String repo) {
        log.info("Fetching PRs for {}/{}", owner, repo);

        return githubWebClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/repos/{owner}/{repo}/pulls")
                        .queryParam("state", "all")
                        .queryParam("per_page", 100)
                        .build(owner, repo))
                .retrieve()
                .bodyToFlux(GitHubPullRequestDto.class)
                .doOnError(e -> log.error("Failed to fetch PRs for {}/{}: {}", owner, repo, e.getMessage()));
    }

    public Flux<GitHubIssueDto> fetchIssuesForRepo(String owner, String repo) {
        log.info("Fetching Issues for {}/{}", owner, repo);

        return githubWebClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/repos/{owner}/{repo}/issues")
                        .queryParam("state", "all")
                        .queryParam("per_page", 100)
                        .build(owner, repo))
                .retrieve()
                .bodyToFlux(GitHubIssueDto.class)
                // GitHub returns PRs in the issues endpoint. Filter them out!
                .filter(issue -> issue.getPullRequest() == null)
                .doOnError(e -> log.error("Error fetching Issues for {}/{}: {}", owner, repo, e.getMessage()));
    }

    /**
     * Fetches all commits associated with a specific PR using GitHub API.
     * This is more reliable than parsing commit messages for PR linking.
     * GET /repos/{owner}/{repo}/pulls/{pull_number}/commits
     */
    public Flux<GitHubCommitDto> fetchPRCommits(String owner, String repo, int prNumber) {
        log.info("Fetching commits for PR #{} in {}/{}", prNumber, owner, repo);

        return githubWebClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/repos/{owner}/{repo}/pulls/{pull_number}/commits")
                        .queryParam("per_page", 100)
                        .build(owner, repo, prNumber))
                .retrieve()
                .bodyToFlux(GitHubCommitDto.class)
                .doOnError(e -> log.error("Error fetching commits for PR #{} in {}/{}: {}", prNumber, owner, repo, e.getMessage()));
    }

}
