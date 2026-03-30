package com.codearcheology.analysis.service;

import com.codearcheology.analysis.entity.Issue;
import com.codearcheology.analysis.entity.PullRequest;
import com.codearcheology.analysis.enums.EnrichmentStatus;
import com.codearcheology.analysis.repository.IssueRepository;
import com.codearcheology.analysis.repository.PullRequestRepository;
import com.codearcheology.repository.entity.Repository;
import com.codearcheology.repository.repository.RepositoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Qualifier;

@Service
@Slf4j
@RequiredArgsConstructor
public class EnrichmentService {

        private final GitHubApiClient gitHubApiClient;
        private final PullRequestRepository prRepository;
        private final IssueRepository issueRepository;
        private final RepositoryRepository repositoryRepository;
        private final CommitLinkingService commitLinkingService;

        @Qualifier("taskExecutor")
        private final Executor taskExecutor;

        @Qualifier("linkingExecutor")
        private final Executor linkingExecutor;

        // Extended regex patterns for comprehensive issue detection
        private static final Pattern ISSUE_PATTERN = Pattern.compile(
                        "(?i)(?:closes?|resolves?|fixes?|addresses?|refs?|references?|see)\\s+#(\\d+)");

        // ─────────────────────────────────────────────────────────────────────────
        // Private helper — atomically update enrichment status in DB
        // ─────────────────────────────────────────────────────────────────────────

        /**
         * Persists an enrichment status transition.
         * Safe to call from any thread (boundedElastic-friendly).
         */
        private void setEnrichmentStatus(Long repoId, EnrichmentStatus status) {
                try {
                        Repository r = repositoryRepository.findById(repoId).orElseThrow();
                        r.setEnrichmentStatus(status);
                        if (status == EnrichmentStatus.FETCHING_PRS) {
                                r.setEnrichmentStartedAt(LocalDateTime.now());
                                r.setEnrichmentCompletedAt(null); // clear any stale value from previous run
                        } else if (status == EnrichmentStatus.COMPLETED || status == EnrichmentStatus.PARTIAL || status == EnrichmentStatus.FAILED) {
                                r.setEnrichmentCompletedAt(LocalDateTime.now());
                        }
                        repositoryRepository.save(r);
                        log.info("[EnrichmentStatus] repo={} → {}", repoId, status);
                } catch (Exception e) {
                        log.error("[EnrichmentStatus] Failed to persist status {} for repo {}: {}", status, repoId,
                                        e.getMessage());
                }
        }

        /**
         * Atomically increments the stored PR / Issue counts.
         * Called once each phase completes so the polling client sees live progress.
         */
        private void updateCounts(Long repoId, int prCount, int issueCount) {
                try {
                        Repository r = repositoryRepository.findById(repoId).orElseThrow();
                        r.setPrCount(prCount);
                        r.setIssueCount(issueCount);
                        repositoryRepository.save(r);
                } catch (Exception e) {
                        log.error("[EnrichmentStatus] Failed to update counts for repo {}: {}", repoId, e.getMessage());
                }
        }

        /**
         * Completes the enrichment pipeline by setting the final status based on warnings.
         * If no warnings, sets COMPLETED. If warnings exist, sets PARTIAL and logs them.
         *
         * @param repoId   The repository ID
         * @param warnings Thread-safe list of warning messages accumulated during the pipeline
         */
        private void completeEnrichment(Long repoId, List<String> warnings) {
                if (warnings.isEmpty()) {
                        setEnrichmentStatus(repoId, EnrichmentStatus.COMPLETED);
                        // Note: setEnrichmentStatus already logs the status transition
                } else {
                        setEnrichmentStatus(repoId, EnrichmentStatus.PARTIAL);
                        // Note: setEnrichmentStatus already logs the status transition
                        log.warn("[EnrichmentStatus] repo={} — PARTIAL with {} warnings:",
                                repoId, warnings.size());
                        warnings.forEach(w -> log.warn("  • {}", w));
                }
        }

        // ─────────────────────────────────────────────────────────────────────────
        // PHASE 1 — Full ingestion (first-time clone)
        // ─────────────────────────────────────────────────────────────────────────

        public void ingestRepositoryMetadata(String owner, String repo, Long internalRepoId) {
                log.info("Starting enrichment extraction for {}/{}", owner, repo);

                Repository repoRef = repositoryRepository.getReferenceById(internalRepoId);

                // Thread-safe list to accumulate non-fatal errors during the pipeline
                List<String> pipelineWarnings = Collections.synchronizedList(new ArrayList<>());
                AtomicLong prCount = new AtomicLong(0);
                AtomicLong issueCount = new AtomicLong(0);

                // ── Status: FETCHING_PRS ──────────────────────────────────────────────
                setEnrichmentStatus(internalRepoId, EnrichmentStatus.FETCHING_PRS);

                // Step 1: Fetch and save all PRs
                Mono<Long> prIngestion = gitHubApiClient.fetchPullRequestsForRepo(owner, repo)
                                .map(dto -> PullRequest.builder()
                                                .prID(dto.getNumber())
                                                .repository(repoRef)
                                                .title(dto.getTitle() != null ? dto.getTitle().replace("\u0000", "") : null)
                                                .body(dto.getBody() != null ? dto.getBody().replace("\u0000", "") : null)
                                                .state(dto.getState())
                                                .createdAt(dto.getCreatedAt())
                                                .mergedAt(dto.getMergedAt())
                                                .build())
                                .buffer(500)
                                .flatMap(batch -> Mono.fromCallable(() -> {
                                        prRepository.saveAll(batch);
                                        return batch.size();
                                })
                                .subscribeOn(Schedulers.boundedElastic())
                                .onErrorResume(e -> {
                                        log.warn("Failed to save PR batch: {}", e.getMessage());
                                        return Mono.just(0);
                                }))
                                .reduce(0, Integer::sum)
                                .map(Long::valueOf)
                                .doOnSuccess(count -> {
                                        prCount.set(count);
                                        log.info("[Enrichment] repo={} — fetched and saved {} PRs for {}/{}",
                                                internalRepoId, count, owner, repo);
                                        // ── Status: FETCHING_ISSUES ───────────────────────────────────────
                                        setEnrichmentStatus(internalRepoId, EnrichmentStatus.FETCHING_ISSUES);
                                        // Live PR count visible while issues are still loading
                                        updateCounts(internalRepoId, count.intValue(),
                                                        (int) issueRepository.countByRepository_Id(internalRepoId));
                                })
                                .onErrorResume(error -> {
                                        String warning = "PR fetch failed: " + error.getMessage();
                                        log.error("[Enrichment] repo={} — {}", internalRepoId, warning);
                                        pipelineWarnings.add(warning);
                                        return Mono.just(0L);
                                });

                // Step 2: Fetch and save all Issues
                Mono<Long> issueIngestion = gitHubApiClient.fetchIssuesForRepo(owner, repo)
                                .map(dto -> Issue.builder()
                                                .issueId(dto.getNumber())
                                                .repository(repoRef)
                                                .title(dto.getTitle() != null ? dto.getTitle().replace("\u0000", "") : null)
                                                .body(dto.getBody() != null ? dto.getBody().replace("\u0000", "") : null)
                                                .state(dto.getState())
                                                .createdAt(dto.getCreatedAt())
                                                .build())
                                .buffer(500)
                                .flatMap(batch -> Mono.fromCallable(() -> {
                                        issueRepository.saveAll(batch);
                                        return batch.size();
                                })
                                .subscribeOn(Schedulers.boundedElastic())
                                .onErrorResume(e -> {
                                        log.warn("Failed to save Issue batch: {}", e.getMessage());
                                        return Mono.just(0);
                                }))
                                .reduce(0, Integer::sum)
                                .map(Long::valueOf)
                                .doOnSuccess(count -> {
                                        issueCount.set(count);
                                        log.info("[Enrichment] repo={} — fetched and saved {} issues for {}/{}",
                                                internalRepoId, count, owner, repo);
                                })
                                .onErrorResume(error -> {
                                        String warning = "Issue fetch failed: " + error.getMessage();
                                        log.error("[Enrichment] repo={} — {}", internalRepoId, warning);
                                        pipelineWarnings.add(warning);
                                        return Mono.just(0L);
                                });

                // Step 3: Wait for BOTH to complete, then trigger linking — no Thread, no sleep
                Mono.when(prIngestion, issueIngestion)
                                .then(Mono.fromRunnable(() -> {
                                        // Log summary before linking
                                        log.info("[Enrichment] repo={} — PR/Issue fetch phase complete. PRs={}, Issues={}, warnings={}",
                                                internalRepoId, prCount.get(), issueCount.get(), pipelineWarnings.size());

                                        // ── Status: LINKING ──────────────────────────────────────────────
                                        setEnrichmentStatus(internalRepoId, EnrichmentStatus.LINKING);
                                        log.info("PR and Issue ingestion complete. Starting commit linking for {}/{}",
                                                        owner, repo);

                                        CompletableFuture<Void> issueLinking = CompletableFuture.runAsync(
                                            () -> commitLinkingService.linkCommitsToIssues(internalRepoId), linkingExecutor);
                                        CompletableFuture<Void> prLinking = CompletableFuture.runAsync(
                                            () -> commitLinkingService.linkCommitsToPullRequests(owner, repo, internalRepoId, pipelineWarnings), linkingExecutor);

                                        CompletableFuture.allOf(issueLinking, prLinking).join();

                                        // ── Final counts + Status: COMPLETED or PARTIAL ─────────────────
                                        int finalPrCount = (int) prRepository.countByRepository_Id(internalRepoId);
                                        int finalIssueCount = (int) issueRepository
                                                        .countByRepository_Id(internalRepoId);
                                        updateCounts(internalRepoId, finalPrCount, finalIssueCount);

                                        // Set final status based on warnings
                                        // completeEnrichment(internalRepoId, pipelineWarnings);
                                }))
                                .subscribeOn(Schedulers.boundedElastic())
                                .subscribe(
                                                null,
                                                error -> {
                                                        log.error("Error in enrichment pipeline for {}/{}: {}", owner,
                                                                        repo, error.getMessage());
                                                        // ── Status: FAILED ───────────────────────────────────────────
                                                        setEnrichmentStatus(internalRepoId, EnrichmentStatus.FAILED);
                                                },
                                                () -> {
                                                        log.info("Enrichment pipeline completed successfully for {}/{}",
                                                                owner, repo);
                                                        completeEnrichment(internalRepoId, pipelineWarnings);
                                                });
        }

        // ─────────────────────────────────────────────────────────────────────────
        // PHASE 2 — Delta enrichment (refresh — Steps 4-7)
        // ─────────────────────────────────────────────────────────────────────────

        /**
         * Fetches only PRs and Issues that were updated *after* {@code lastSync}
         * (Step 5 of the 8-step flow), upserts them into the DB (Step 6), then
         * re-runs commit linking for the repository (Step 7).
         *
         * <p>
         * This method is fire-and-forget: it subscribes on a bounded-elastic
         * thread and never blocks the caller. All errors are caught and logged so
         * they cannot crash the refresh pipeline.
         *
         * @param owner          GitHub repository owner (e.g. "octocat")
         * @param repo           GitHub repository name (e.g. "Hello-World")
         * @param internalRepoId Our internal DB id for the repository
         * @param lastSync       The timestamp captured at the START of the refresh
         *                       (before Git ingestion), used as the "since" window
         */
        public void refreshEnrich(String owner, String repo, Long internalRepoId, LocalDateTime lastSync) {
                log.info("Starting DELTA enrichment for {}/{} since {}", owner, repo, lastSync);

                Repository repoRef = repositoryRepository.getReferenceById(internalRepoId);

                // Convert lastSync to UTC ISO-8601 for GitHub's ?since= query param
                ZonedDateTime sinceZdt = lastSync.atZone(ZoneOffset.UTC);
                String sinceIso = sinceZdt.format(DateTimeFormatter.ISO_INSTANT);

                // Thread-safe list to accumulate non-fatal errors during the pipeline
                List<String> pipelineWarnings = Collections.synchronizedList(new ArrayList<>());
                AtomicLong prDeltaCount = new AtomicLong(0);
                AtomicLong issueDeltaCount = new AtomicLong(0);

                // ── Status: FETCHING_PRS ──────────────────────────────────────────────
                setEnrichmentStatus(internalRepoId, EnrichmentStatus.FETCHING_PRS);

                // ── Step 5a: Fetch delta PRs ──────────────────────────────────────────
                Mono<Integer> prDelta = gitHubApiClient.fetchPullRequestsSince(owner, repo, sinceZdt)
                                .flatMap(dto -> Mono.fromCallable(() -> {
                                        // Upsert: update if exists, insert if new
                                        PullRequest pr = prRepository
                                                        .findByPrIDAndRepository_Id(dto.getNumber(), internalRepoId)
                                                        .orElseGet(() -> PullRequest.builder()
                                                                        .prID(dto.getNumber())
                                                                        .repository(repoRef)
                                                                        .build());
                                        pr.setTitle(dto.getTitle() != null ? dto.getTitle().replace("\u0000", "") : null);
                                        pr.setBody(dto.getBody() != null ? dto.getBody().replace("\u0000", "") : null);
                                        pr.setState(dto.getState());
                                        pr.setCreatedAt(dto.getCreatedAt());
                                        pr.setMergedAt(dto.getMergedAt());
                                        return prRepository.save(pr);
                                }).subscribeOn(Schedulers.boundedElastic())
                                .onErrorResume(e -> {
                                        log.warn("Failed to update delta PR: {}", e.getMessage());
                                        return Mono.empty();
                                }))
                                .count()
                                .map(Long::intValue)
                                .doOnSuccess(count -> {
                                        prDeltaCount.set(count);
                                        log.info("[Enrichment] repo={} — delta PR upsert: {} PRs processed for {}/{}",
                                                internalRepoId, count, owner, repo);
                                        // ── Status: FETCHING_ISSUES ───────────────────────────────────────
                                        setEnrichmentStatus(internalRepoId, EnrichmentStatus.FETCHING_ISSUES);
                                        // Update running PR count so polling clients see live data
                                        updateCounts(internalRepoId,
                                                        (int) prRepository.countByRepository_Id(internalRepoId),
                                                        (int) issueRepository.countByRepository_Id(internalRepoId));
                                })
                                .onErrorResume(e -> {
                                        String warning = "Delta PR fetch failed: " + e.getMessage();
                                        log.error("[Enrichment] repo={} — {}", internalRepoId, warning);
                                        pipelineWarnings.add(warning);
                                        return Mono.just(0);
                                });

                // ── Step 5b: Fetch delta Issues ────────────────────────────────────────
                Mono<Integer> issueDelta = gitHubApiClient.fetchIssuesSince(owner, repo, sinceIso)
                                .flatMap(dto -> Mono.fromCallable(() -> {
                                        // Upsert: update if exists, insert if new
                                        Issue issue = issueRepository
                                                        .findByRepository_IdAndIssueId(internalRepoId, dto.getNumber())
                                                        .orElseGet(() -> Issue.builder()
                                                                        .issueId(dto.getNumber())
                                                                        .repository(repoRef)
                                                                        .build());
                                        issue.setTitle(dto.getTitle() != null ? dto.getTitle().replace("\u0000", "") : null);
                                        issue.setBody(dto.getBody() != null ? dto.getBody().replace("\u0000", "") : null);
                                        issue.setState(dto.getState());
                                        issue.setCreatedAt(dto.getCreatedAt());
                                        return issueRepository.save(issue);
                                }).subscribeOn(Schedulers.boundedElastic())
                                .onErrorResume(e -> {
                                        log.warn("Failed to update delta Issue: {}", e.getMessage());
                                        return Mono.empty();
                                }))
                                .count()
                                .map(Long::intValue)
                                .doOnSuccess(count -> {
                                        issueDeltaCount.set(count);
                                        log.info("[Enrichment] repo={} — delta Issue upsert: {} issues processed for {}/{}",
                                                internalRepoId, count, owner, repo);
                                })
                                .onErrorResume(e -> {
                                        String warning = "Delta Issue fetch failed: " + e.getMessage();
                                        log.error("[Enrichment] repo={} — {}", internalRepoId, warning);
                                        pipelineWarnings.add(warning);
                                        return Mono.just(0);
                                });

                // ── Steps 6 & 7: Wait for both fetches, then re-link commits ──────────
                Mono.when(prDelta, issueDelta)
                                .then(Mono.fromRunnable(() -> {
                                        // Log summary before linking
                                        log.info("[Enrichment] repo={} — delta fetch phase complete. deltaPRs={}, deltaIssues={}, warnings={}",
                                                internalRepoId, prDeltaCount.get(), issueDeltaCount.get(), pipelineWarnings.size());

                                        // ── Status: LINKING ──────────────────────────────────────────────
                                        setEnrichmentStatus(internalRepoId, EnrichmentStatus.LINKING);
                                        log.info("Delta PR/Issue save complete. Re-linking commits for {}/{}", owner,
                                                        repo);

                                        CompletableFuture<Void> issueDeltaLinking = CompletableFuture.runAsync(
                                            () -> commitLinkingService.linkCommitsToIssues(internalRepoId), linkingExecutor);
                                        CompletableFuture<Void> prDeltaLinking = CompletableFuture.runAsync(
                                            () -> commitLinkingService.linkCommitsToPullRequests(owner, repo, internalRepoId, pipelineWarnings), linkingExecutor);

                                        CompletableFuture.allOf(issueDeltaLinking, prDeltaLinking).join();

                                        // ── Final counts + Status: COMPLETED or PARTIAL ─────────────────
                                        int finalPrCount = (int) prRepository.countByRepository_Id(internalRepoId);
                                        int finalIssueCount = (int) issueRepository
                                                        .countByRepository_Id(internalRepoId);
                                        updateCounts(internalRepoId, finalPrCount, finalIssueCount);

                                        // Set final status based on warnings
                                        // completeEnrichment(internalRepoId, pipelineWarnings);
                                }))
                                .subscribeOn(Schedulers.boundedElastic())
                                .subscribe(
                                                null,
                                                error -> {
                                                        log.error("Error in delta enrichment pipeline for {}/{}: {}",
                                                                        owner, repo, error.getMessage());
                                                        // ── Status: FAILED ───────────────────────────────────────────
                                                        setEnrichmentStatus(internalRepoId, EnrichmentStatus.FAILED);
                                                },
                                                () -> {
                                                        log.info("Delta enrichment pipeline completed successfully for {}/{}",
                                                                owner, repo);
                                                        completeEnrichment(internalRepoId, pipelineWarnings);
                                                });
        }

        /**
         * Exposes a utility for Developer A's commit pipeline.
         * When Developer A parses a raw commit message, they can call this to extract
         * the Issue IDs and establish the @ManyToMany database relationship.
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