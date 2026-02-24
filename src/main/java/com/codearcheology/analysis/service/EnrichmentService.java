package com.codearcheology.analysis.service;

import com.codearcheology.analysis.entity.Issue;
import com.codearcheology.analysis.entity.PullRequest;
import com.codearcheology.analysis.repository.IssueRepository;
import com.codearcheology.analysis.repository.PullRequestRepository;
import com.codearcheology.repository.entity.Repository;
import com.codearcheology.repository.repository.RepositoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@Slf4j
@RequiredArgsConstructor
public class EnrichmentService {

    private final GitHubApiClient gitHubApiClient;
    private final PullRequestRepository prRepository;
    private final IssueRepository issueRepository;
    private final RepositoryRepository repositoryRepository;
    private final CommitLinkingService commitLinkingService;

    // Extended regex patterns for comprehensive issue detection
    private static final Pattern ISSUE_PATTERN = Pattern.compile(
            "(?i)(?:closes?|resolves?|fixes?|addresses?|refs?|references?|see)\\s+#(\\d+)");

    public void ingestRepositoryMetadata(String owner, String repo, Long internalRepoId) {
        log.info("Starting enrichment extraction for {}/{}", owner, repo);

        Repository repoRef = repositoryRepository.getReferenceById(internalRepoId);

        // Step 1: Fetch and save PRs
        gitHubApiClient.fetchPullRequestsForRepo(owner, repo)
                .map(dto -> PullRequest.builder()
                        .prID(dto.getNumber())
                        .repository(repoRef)
                        .title(dto.getTitle())
                        .body(dto.getBody())
                        .state(dto.getState())
                        .createdAt(dto.getCreatedAt())
                        .mergedAt(dto.getMergedAt())
                        .build())
                .doOnNext(prRepository::save)
                .subscribe(
                        pr -> log.debug("Saved PR #{}", pr.getPrID()),
                        error -> log.error("Error processing PR stream", error),
                        () -> log.info("Completed PR ingestion for {}/{}", owner, repo)
                );

        // Step 2: Fetch and save Issues
        gitHubApiClient.fetchIssuesForRepo(owner, repo)
                .map(dto -> Issue.builder()
                        .issueId(dto.getNumber())
                        .repository(repoRef)
                        .title(dto.getTitle())
                        .body(dto.getBody())
                        .state(dto.getState())
                        .createdAt(dto.getCreatedAt())
                        .build())
                .doOnNext(issueRepository::save)
                .subscribe(
                        issue -> log.debug("Saved Issue #{}", issue.getIssueId()),
                        error -> log.error("Error processing Issue stream", error),
                        () -> {
                            log.info("Completed Issue ingestion for {}/{}", owner, repo);
                            // Schedule async linking after a brief delay to ensure PRs/Issues are saved
                            scheduleLinking(owner, repo, internalRepoId);
                        }
                );
    }

    /**
     * Schedule async linking after enrichment is complete.
     * Uses a small delay to ensure database saves are flushed.
     */
    private void scheduleLinking(String owner, String repo, Long repositoryId) {
        new Thread(() -> {
            try {
                // Brief delay to ensure async saves complete
                Thread.sleep(2000);
                
                // Link commits to issues
                commitLinkingService.linkCommitsToIssues(repositoryId);
                
                // Link commits to PRs using GitHub API
                commitLinkingService.linkCommitsToPullRequests(owner, repo, repositoryId);
            } catch (Exception e) {
                log.error("Error in scheduled linking for repository {}", repositoryId, e);
            }
        }).start();
    }

    /**
     * Exposes a utility for Developer A's commit pipeline.
     * When Developer A parses a raw commit message, they can call this to extract the Issue IDs
     * and establish the @ManyToMany database relationship.
     */
    public Set<Long> extractLinkedIssueNumbers(String commitMessage) {
        Set<Long> linkedIssues = new HashSet<>();
        if (commitMessage == null) return linkedIssues;

        Matcher matcher = ISSUE_PATTERN.matcher(commitMessage);
        while (matcher.find()) {
            linkedIssues.add(Long.parseLong(matcher.group(1)));
        }
        return linkedIssues;
    }
}
