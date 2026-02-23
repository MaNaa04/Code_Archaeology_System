package com.codearcheology.analysis.service;

import com.codearcheology.analysis.entity.PullRequest;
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

   private final RepositoryRepository repositoryRepository;


    // Regex to find standard GitHub issue linkages in text
    private static final Pattern ISSUE_PATTERN = Pattern.compile("(?i)(?:fixes|closes|resolves)\\s+#(\\d+)");

    public void ingestRepositoryMetadata(String owner, String repo, Long internalRepoId) {
        log.info("Starting enrichment extraction for {}/{}", owner, repo);

        Repository repoRef = repositoryRepository.getReferenceById(internalRepoId);

        gitHubApiClient.fetchPullRequestsForRepo(owner, repo)
                .map(dto -> PullRequest.builder()
                        .prID(dto.getNumber()) // Map the GitHub PR number as our Primary Key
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
            linkedIssues.add(Long.parseLong(matcher.group(1))); // Extracts the "42" from "Fixes #42"
        }
        return linkedIssues;
    }


    }


