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
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.HashSet;
import java.util.List;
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

                // Step 1: Fetch and save all PRs
                Mono<List<PullRequest>> prIngestion = gitHubApiClient.fetchPullRequestsForRepo(owner, repo)
                                .map(dto -> PullRequest.builder()
                                                .prID(dto.getNumber())
                                                .repository(repoRef)
                                                .title(dto.getTitle())
                                                .body(dto.getBody())
                                                .state(dto.getState())
                                                .createdAt(dto.getCreatedAt())
                                                .mergedAt(dto.getMergedAt())
                                                .build())
                                .collectList()
                                .flatMap(prs -> Mono.fromCallable(() -> prRepository.saveAll(prs))
                                                .subscribeOn(Schedulers.boundedElastic()))
                                .doOnSuccess(prs -> log.info("Saved {} PRs for {}/{}", prs.size(), owner, repo))
                                .doOnError(error -> log.error("Error during PR ingestion for {}/{}", owner, repo,
                                                error))
                                .onErrorReturn(List.of());

                // Step 2: Fetch and save all Issues
                Mono<List<Issue>> issueIngestion = gitHubApiClient.fetchIssuesForRepo(owner, repo)
                                .map(dto -> Issue.builder()
                                                .issueId(dto.getNumber())
                                                .repository(repoRef)
                                                .title(dto.getTitle())
                                                .body(dto.getBody())
                                                .state(dto.getState())
                                                .createdAt(dto.getCreatedAt())
                                                .build())
                                .collectList()
                                .flatMap(issues -> Mono.fromCallable(() -> issueRepository.saveAll(issues))
                                                .subscribeOn(Schedulers.boundedElastic()))
                                .doOnSuccess(issues -> log.info("Saved {} issues for {}/{}", issues.size(), owner,
                                                repo))
                                .doOnError(error -> log.error("Error during Issue ingestion for {}/{}", owner, repo,
                                                error))
                                .onErrorReturn(List.of());

                // Step 3: Wait for BOTH to complete, then trigger linking — no Thread, no sleep
                Mono.when(prIngestion, issueIngestion)
                                .then(Mono.fromRunnable(() -> {
                                        log.info("PR and Issue ingestion complete. Starting commit linking for {}/{}",
                                                        owner, repo);
                                        commitLinkingService.linkCommitsToIssues(internalRepoId);
                                        commitLinkingService.linkCommitsToPullRequests(owner, repo, internalRepoId);
                                }))
                                .subscribeOn(Schedulers.boundedElastic())
                                .subscribe(
                                                null,
                                                error -> log.error("Error in enrichment pipeline for {}/{}: {}", owner,
                                                                repo, error.getMessage()),
                                                () -> log.info("Enrichment pipeline completed successfully for {}/{}",
                                                                owner, repo));
        }

        /**
         * Exposes a utility for Developer A's commit pipeline.
         * When Developer A parses a raw commit message, they can call this to extract
         * the Issue IDs
         * and establish the @ManyToMany database relationship.
         */
        public Set<Long> extractLinkedIssueNumbers(String commitMessage) {
                Set<Long> linkedIssues = new HashSet<>();
                if (commitMessage == null)
                        return linkedIssues;

                Matcher matcher = ISSUE_PATTERN.matcher(commitMessage);
                while (matcher.find()) {
                        linkedIssues.add(Long.parseLong(matcher.group(1)));
                }
                return linkedIssues;
        }
}