package com.codearcheology.analysis.service;

import com.codearcheology.analysis.entity.Issue;
import com.codearcheology.analysis.entity.PullRequest;
import com.codearcheology.analysis.repository.IssueRepository;
import com.codearcheology.analysis.repository.PullRequestRepository;
import com.codearcheology.repository.entity.Commit;
import com.codearcheology.repository.entity.CommitIssue;
import com.codearcheology.repository.entity.CommitPullRequest;
import com.codearcheology.repository.repository.CommitIssueRepository;
import com.codearcheology.repository.repository.CommitPullRequestRepository;
import com.codearcheology.repository.repository.CommitRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class CommitLinkingService {

    private final CommitRepository commitRepository;
    private final IssueRepository issueRepository;
    private final PullRequestRepository pullRequestRepository;
    private final CommitIssueRepository commitIssueRepository;
    private final CommitPullRequestRepository commitPullRequestRepository;
    private final GitHubApiClient gitHubApiClient;

    // Extended regex patterns for issue linking
    private static final Pattern CLOSE_KEYWORD_PATTERN = Pattern.compile(
            "(?i)(?:closes?|resolves?|fixes?|addresses?|refs?|references?|see)\\s+#(\\d+)");

    private static final Pattern MERGE_PR_PATTERN = Pattern.compile(
            "(?i)merge pull request #(\\d+)");

    /**
     * Links commits to issues by scanning commit messages for issue references.
     * Called from the enrichment reactive pipeline on boundedElastic scheduler.
     */
    public void linkCommitsToIssues(Long repositoryId) {
        log.info("Starting commit-issue linking for repository {}", repositoryId);

        try {
            List<Commit> commits = commitRepository.findByRepositoryId(repositoryId);
            List<Issue> issues = issueRepository.findByRepository_Id(repositoryId);

            if (commits.isEmpty() || issues.isEmpty()) {
                log.info("No commits or issues found for repository {}, skipping linking", repositoryId);
                return;
            }

            // Create a set of valid GitHub issue numbers for quick lookup
            Set<Long> validIssueIds = issues.stream()
                    .map(Issue::getIssueId) // getIssueId() = GitHub issue number (per-repo)
                    .collect(Collectors.toSet());

            int linkedCount = 0;

            for (Commit commit : commits) {
                Set<Long> linkedIssueNumbers = extractIssueNumbers(commit.getCommitMessage());

                for (Long issueNumber : linkedIssueNumbers) {
                    // Only link if the issue exists in our database for THIS repository
                    if (validIssueIds.contains(issueNumber)) {
                        // Look up by (repositoryId + GitHub issue number), not by surrogate PK
                        Issue issue = issueRepository
                                .findByRepository_IdAndIssueId(repositoryId, issueNumber)
                                .orElse(null);

                        if (issue != null && !commitIssueRepository
                                .existsByCommit_IdAndIssue_Id(commit.getId(), issue.getId())) {
                            CommitIssue commitIssue = CommitIssue.builder()
                                    .commit(commit)
                                    .issue(issue)
                                    .build();
                            commitIssueRepository.save(commitIssue);
                            linkedCount++;
                        }
                    }
                }
            }

            log.info("Linked {} commit-issue relationships for repository {}", linkedCount, repositoryId);
        } catch (Exception e) {
            log.error("Error during commit-issue linking for repository {}", repositoryId, e);
        }
    }

    /**
     * Links commits to PRs using GitHub API - more reliable than message parsing.
     * Uses reactive approach with bounded elastic scheduler for blocking calls.
     * Processes up to 20 PRs concurrently for significantly improved performance.
     * Called from the enrichment reactive pipeline on boundedElastic scheduler.
     */
    public void linkCommitsToPullRequests(String owner, String repo, Long repositoryId) {
        log.info("Starting commit-PR linking for {}/{}", owner, repo);

        try {
            List<PullRequest> prs = pullRequestRepository.findByRepository_Id(repositoryId);

            if (prs.isEmpty()) {
                log.info("No PRs found for repository {}, skipping PR linking", repositoryId);
                return;
            }

            AtomicInteger totalLinked = new AtomicInteger();

            Flux.fromIterable(prs)
                    .flatMap(pr -> gitHubApiClient.fetchPRCommits(owner, repo, (int) pr.getPrID())
                            .map(ghCommit -> ghCommit.getSha())
                            .collectList()
                            .flatMap(prCommitShas -> Mono.fromRunnable(() -> {
                                for (String sha : prCommitShas) {
                                    if (sha != null && sha.length() >= 7) {
                                        String shortSha = sha.substring(0, 7);

                                        commitRepository.findByRepository_IdAndShortHash(repositoryId, shortSha)
                                                .ifPresent(commit -> {
                                                    if (!commitPullRequestRepository
                                                            .existsByCommit_IdAndPullRequest_PrID(
                                                                    commit.getId(), pr.getPrID())) {
                                                        CommitPullRequest cpr = CommitPullRequest.builder()
                                                                .commit(commit)
                                                                .pullRequest(pr)
                                                                .build();
                                                        commitPullRequestRepository.save(cpr);
                                                        totalLinked.getAndIncrement();
                                                        log.debug("Linked commit {} to PR #{}", shortSha, pr.getPrID());
                                                    }
                                                });
                                    }
                                }
                                log.info("Linked commits to PR #{}", pr.getPrID());
                            }).subscribeOn(Schedulers.boundedElastic()))
                            .onErrorResume(e -> {
                                log.warn("Failed to link commits for PR #{}: {}", pr.getPrID(), e.getMessage());
                                return Mono.empty();
                            }), 20)
                    .then()
                    .block();

            log.info("Completed commit-PR linking for {}/{}, total links: {}", owner, repo, totalLinked);
        } catch (Exception e) {
            log.error("Error during commit-PR linking for {}/{}", owner, repo, e);
        }
    }

    /**
     * Extract issue numbers from commit message using extended regex patterns.
     */
    public Set<Long> extractIssueNumbers(String commitMessage) {
        Set<Long> linkedIssues = new HashSet<>();
        if (commitMessage == null)
            return linkedIssues;

        Matcher matcher = CLOSE_KEYWORD_PATTERN.matcher(commitMessage);
        while (matcher.find()) {
            try {
                linkedIssues.add(Long.parseLong(matcher.group(1)));
            } catch (NumberFormatException e) {
                log.warn("Invalid issue number in commit message: {}", matcher.group(1));
            }
        }
        return linkedIssues;
    }

    /**
     * Extract PR numbers from merge commit messages.
     */
    public Set<Long> extractPRNumbers(String commitMessage) {
        Set<Long> linkedPRs = new HashSet<>();
        if (commitMessage == null)
            return linkedPRs;

        Matcher matcher = MERGE_PR_PATTERN.matcher(commitMessage);
        while (matcher.find()) {
            try {
                linkedPRs.add(Long.parseLong(matcher.group(1)));
            } catch (NumberFormatException e) {
                log.warn("Invalid PR number in commit message: {}", matcher.group(1));
            }
        }
        return linkedPRs;
    }
}