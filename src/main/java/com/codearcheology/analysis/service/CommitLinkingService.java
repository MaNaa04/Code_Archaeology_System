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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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

    @Value("${github.enrichment.pr-commit-concurrency:8}")
    private int prCommitConcurrency;

    // Extended regex patterns for issue linking
    private static final Pattern CLOSE_KEYWORD_PATTERN = Pattern.compile(
            "(?i)(?:closes?|resolves?|fixes?|addresses?|refs?|references?|see)\\s+#(\\d+)");

    private static final Pattern MERGE_PR_PATTERN = Pattern.compile(
            "(?i)merge pull request #(\\d+)");

    // Pattern for squash-merge commits: "feat: add X (#1234)" or "fix: bug (#567)"
    private static final Pattern PR_SQUASH_PATTERN = Pattern.compile(
            "\\(#(\\d+)\\)\\s*$", Pattern.MULTILINE);

    // Pattern for closing-keyword style: "closes #123", "fixes #456", "resolves #789"
    private static final Pattern PR_CLOSING_KEYWORD_PATTERN = Pattern.compile(
            "(?i)(?:closes?|fixes?|resolves?)\\s+#(\\d+)");

    // Pattern for PR number at start of message: "#1234 Fix login bug"
    private static final Pattern PR_NUMBER_AT_START_PATTERN = Pattern.compile(
            "^#(\\d+)\\b");

    /**
     * Links commits to issues by scanning commit messages for issue references.
     * Called from the enrichment reactive pipeline on boundedElastic scheduler.
     */
    public void linkCommitsToIssues(Long repositoryId) {
        log.info("[CommitLinking] repo={} — starting commit-issue linking", repositoryId);
        try {
            List<Commit> commits = commitRepository.findByRepositoryId(repositoryId);
            List<Issue> issues = issueRepository.findByRepository_Id(repositoryId);

            log.info("[CommitLinking] repo={} — found {} commits, {} issues in DB",
                    repositoryId, commits.size(), issues.size());

            if (commits.isEmpty()) {
                log.warn("[CommitLinking] repo={} — SKIPPING: no commits found in DB. " +
                        "Check if Git ingestion completed successfully.", repositoryId);
                return;
            }

            if (issues.isEmpty()) {
                log.warn("[CommitLinking] repo={} — SKIPPING: no issues found in DB. " +
                        "Check if GitHubApiClient.fetchIssuesForRepo() succeeded or if repo has no issues.", repositoryId);
                return;
            }

            // ✅ Build lookup map once — eliminates per-match SELECT
            Map<Long, Issue> issueByNumber = issues.stream()
                    .collect(Collectors.toMap(Issue::getIssueId, i -> i));

            // ✅ Load existing links once as a Set — eliminates per-link existsBy() SELECT
            Set<String> existingLinks = commitIssueRepository
                    .findByCommit_RepositoryId(repositoryId)
                    .stream()
                    .map(ci -> ci.getCommit().getId() + ":" + ci.getIssue().getId())
                    .collect(Collectors.toSet());

            List<CommitIssue> buffer = new ArrayList<>();
            final int BATCH = 500;
            int linkedCount = 0;

            for (Commit commit : commits) {
                Set<Long> issueNumbers = extractIssueNumbers(commit.getCommitMessage());
                for (Long num : issueNumbers) {
                    Issue issue = issueByNumber.get(num);
                    if (issue == null) continue;

                    String key = commit.getId() + ":" + issue.getId();
                    if (existingLinks.contains(key)) continue;

                    buffer.add(CommitIssue.builder().commit(commit).issue(issue).build());
                    existingLinks.add(key); // prevent duplicate within this run
                    linkedCount++;

                    // ✅ Batch flush
                    if (buffer.size() >= BATCH) {
                        commitIssueRepository.saveAll(buffer);
                        buffer.clear();
                    }
                }
            }

            if (!buffer.isEmpty()) commitIssueRepository.saveAll(buffer);

            log.info("[CommitLinking] repo={} — completed issue linking, linked={} commit-issue relationships",
                    repositoryId, linkedCount);
        } catch (Exception e) {
            log.error("[CommitLinking] repo={} — FAILED with exception: {}", repositoryId, e.getMessage(), e);
        }
    }

    /**
     * Links commits to PRs using a two-pass strategy for maximum efficiency:
     * - Pass 1: Message-based linking (zero API calls) — covers merge + squash commits
     * - Pass 2: API-based linking only for PRs that weren't linked in Pass 1 (rebased PRs)
     * Called from the enrichment reactive pipeline on boundedElastic scheduler.
     *
     * @param owner        GitHub repository owner
     * @param repo         GitHub repository name
     * @param repositoryId Internal DB repository ID
     * @param warnings     Thread-safe list to accumulate non-fatal warnings (nullable for backward compatibility)
     */
    public void linkCommitsToPullRequests(String owner, String repo, Long repositoryId, List<String> warnings) {
        log.info("[CommitLinking] repo={} — starting two-pass commit-PR linking for {}/{}", repositoryId, owner, repo);
        try {
            List<PullRequest> prs = pullRequestRepository.findByRepository_Id(repositoryId);

            log.info("[CommitLinking] repo={} — found {} PRs in DB", repositoryId, prs.size());

            if (prs.isEmpty()) {
                log.warn("[CommitLinking] repo={} — SKIPPING PR linking: no PRs found in DB. " +
                        "Check if GitHubApiClient.fetchPullRequestsForRepo() succeeded.", repositoryId);
                return;
            }

            // Pass 1: Fast message-based linking (zero API calls)
            int messageLinked = linkCommitsToPRsByMessage(repositoryId);
            log.info("[CommitLinking] repo={} — Pass 1 (message-based) completed: {} links created",
                    repositoryId, messageLinked);

            // Pass 2: API-based linking for PRs that had 0 links from Pass 1
            Set<Long> linkedPrIds = commitPullRequestRepository.findLinkedPrIdsByRepoId(repositoryId);

            List<PullRequest> unlinkedPrs = prs.stream()
                    .filter(pr -> !linkedPrIds.contains(pr.getPrID()))
                    .collect(Collectors.toList());

            log.info("[CommitLinking] repo={} — {} PRs still unlinked after message pass, " +
                    "fetching via API", repositoryId, unlinkedPrs.size());

            if (!unlinkedPrs.isEmpty()) {
                int apiLinked = linkCommitsToPRsByApi(owner, repo, repositoryId, unlinkedPrs, warnings);
                log.info("[CommitLinking] repo={} — Pass 2 (API-based) completed: {} links created",
                        repositoryId, apiLinked);
            }

            log.info("[CommitLinking] repo={} — completed PR linking for {}/{}", repositoryId, owner, repo);
        } catch (Exception e) {
            log.error("[CommitLinking] repo={} — PR linking FAILED for {}/{}: {}",
                    repositoryId, owner, repo, e.getMessage(), e);
        }
    }

    /**
     * Pass 1: Links commits to PRs by parsing commit messages.
     * Covers merge commits ("Merge pull request #123") and squash commits ("feat: add X (#123)").
     * Zero API calls — extremely fast.
     *
     * @return Number of links created
     */
    private int linkCommitsToPRsByMessage(Long repositoryId) {
        log.info("[CommitLinking] repo={} — starting message-based PR linking", repositoryId);

        // Load all PRs into a map: prNumber -> PullRequest (one DB query)
        Map<Long, PullRequest> prByNumber = pullRequestRepository
                .findByRepository_Id(repositoryId)
                .stream()
                .collect(Collectors.toMap(PullRequest::getPrID, pr -> pr, (a, b) -> a));

        if (prByNumber.isEmpty()) {
            log.warn("[CommitLinking] repo={} — no PRs in DB, cannot link", repositoryId);
            return 0;
        }

        // Load all commits for this repo (one query)
        List<Commit> commits = commitRepository.findByRepositoryId(repositoryId);

        if (commits.isEmpty()) {
            log.warn("[CommitLinking] repo={} — no commits in DB, cannot link", repositoryId);
            return 0;
        }

        // Load existing links once — eliminates per-link existsBy() SELECT
        Set<String> existingLinks = commitPullRequestRepository
                .findByCommit_RepositoryId(repositoryId)
                .stream()
                .map(cpr -> cpr.getCommit().getId() + ":" + cpr.getPullRequest().getPrID())
                .collect(Collectors.toSet());

        List<CommitPullRequest> buffer = new ArrayList<>();
        final int BATCH = 500;
        int linkedCount = 0;

        for (Commit commit : commits) {
            String msg = commit.getCommitMessage();
            if (msg == null) continue;

            Long prNumber = extractPrNumberFromMessage(msg);
            if (prNumber == null) continue;

            PullRequest pr = prByNumber.get(prNumber);
            if (pr == null) continue; // PR not in our DB (filtered out / not fetched)

            String key = commit.getId() + ":" + pr.getPrID();
            if (existingLinks.contains(key)) continue;

            buffer.add(CommitPullRequest.builder().commit(commit).pullRequest(pr).build());
            existingLinks.add(key); // prevent duplicate within this run
            linkedCount++;

            // Batch flush
            if (buffer.size() >= BATCH) {
                commitPullRequestRepository.saveAll(buffer);
                buffer.clear();
            }
        }

        if (!buffer.isEmpty()) {
            commitPullRequestRepository.saveAll(buffer);
        }

        log.info("[CommitLinking] repo={} — message-based linking complete. commits={}, prs={}, links={}",
                repositoryId, commits.size(), prByNumber.size(), linkedCount);
        return linkedCount;
    }

    /**
     * Pass 2: Links commits to PRs via GitHub API for PRs not covered by message parsing.
     * Uses throttling to avoid rate limits and 504 errors.
     *
     * @param owner        GitHub repository owner
     * @param repo         GitHub repository name
     * @param repositoryId Internal DB repository ID
     * @param unlinkedPrs  PRs that weren't linked in Pass 1
     * @param warnings     Thread-safe list to accumulate non-fatal warnings (nullable)
     * @return Number of links created
     */
    private int linkCommitsToPRsByApi(String owner, String repo, Long repositoryId,
                                       List<PullRequest> unlinkedPrs, List<String> warnings) {
        // Build short-hash → Commit map once
        Map<String, Commit> commitByShortHash = commitRepository
                .findByRepositoryId(repositoryId)
                .stream()
                .collect(Collectors.toMap(
                        Commit::getShortHash,
                        c -> c,
                        (a, b) -> a // keep first on collision
                ));

        // Load existing PR links once
        Set<String> existingLinks = commitPullRequestRepository
                .findByCommit_RepositoryId(repositoryId)
                .stream()
                .map(cpr -> cpr.getCommit().getId() + ":" + cpr.getPullRequest().getPrID())
                .collect(Collectors.toSet());

        AtomicInteger totalLinked = new AtomicInteger();
        List<CommitPullRequest> buffer = Collections.synchronizedList(new ArrayList<>());
        final int BATCH = 500;

        // Throttle: process with delay to avoid 504s (20 req/s max)
        Flux.fromIterable(unlinkedPrs)
                .delayElements(Duration.ofMillis(50)) // 20 req/s max
                .flatMap(pr -> gitHubApiClient.fetchPRCommits(owner, repo, (int) pr.getPrID())
                        .delaySubscription(Duration.ofMillis(100))  // 4 concurrent × 100ms = ~40 req/sec
                        .map(ghCommit -> ghCommit.getSha())
                        .collectList()
                        .flatMap(shas -> Mono.fromRunnable(() -> {
                            for (String sha : shas) {
                                if (sha == null || sha.length() < 7) continue;
                                String shortSha = sha.substring(0, 7);
                                Commit commit = commitByShortHash.get(shortSha);
                                if (commit == null) continue;

                                String key = commit.getId() + ":" + pr.getPrID();
                                if (existingLinks.contains(key)) continue;

                                buffer.add(CommitPullRequest.builder()
                                        .commit(commit).pullRequest(pr).build());
                                existingLinks.add(key);
                                totalLinked.incrementAndGet();

                                // Flush when buffer is large enough
                                if (buffer.size() >= BATCH) {
                                    List<CommitPullRequest> toSave;
                                    synchronized (buffer) {
                                        toSave = new ArrayList<>(buffer);
                                        buffer.clear();
                                    }
                                    commitPullRequestRepository.saveAll(toSave);
                                }
                            }
                            log.debug("Linked commits to PR #{}", pr.getPrID());
                        }).subscribeOn(Schedulers.boundedElastic()))
                        .onErrorResume(e -> {
                            String warning = "PR #" + pr.getPrID() + " link failed: " + e.getMessage();
                            log.warn("[CommitLinking] {}", warning);
                            if (warnings != null) {
                                warnings.add(warning);
                            }
                            return Mono.empty();
                        }), 4) // Reduced concurrency from 20 to 4 to avoid 504s
                .then()
                .block();

        // Flush remainder
        if (!buffer.isEmpty()) {
            commitPullRequestRepository.saveAll(buffer);
        }

        return totalLinked.get();
    }

    /**
     * Extracts a PR number from commit message.
     * Handles both merge commits ("Merge pull request #123") and squash commits ("feat: X (#123)").
     *
     * @return PR number if found, null otherwise
     */
    private Long extractPrNumberFromMessage(String message) {
        if (message == null) return null;

        // Priority 1: explicit merge commit — "Merge pull request #123"
        Matcher m1 = MERGE_PR_PATTERN.matcher(message);
        if (m1.find()) {
            try { return Long.parseLong(m1.group(1)); } catch (NumberFormatException ignored) {}
        }

        // Priority 2: squash merge footer — "feat: add X (#1234)"
        Matcher m2 = PR_SQUASH_PATTERN.matcher(message);
        if (m2.find()) {
            try { return Long.parseLong(m2.group(1)); } catch (NumberFormatException ignored) {}
        }

        // Priority 3: closing keyword — "closes #123", "fixes #456", "resolves #789"
        Matcher m3 = PR_CLOSING_KEYWORD_PATTERN.matcher(message);
        if (m3.find()) {
            try { return Long.parseLong(m3.group(1)); } catch (NumberFormatException ignored) {}
        }

        // Priority 4: PR number at start — "#1234 Fix login bug"
        Matcher m4 = PR_NUMBER_AT_START_PATTERN.matcher(message);
        if (m4.find()) {
            try { return Long.parseLong(m4.group(1)); } catch (NumberFormatException ignored) {}
        }

        return null;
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