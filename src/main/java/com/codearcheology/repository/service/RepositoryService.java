package com.codearcheology.repository.service;

import com.codearcheology.analysis.service.EnrichmentService;
import com.codearcheology.config.StorageConfig;
import com.codearcheology.repository.entity.Repository;
import com.codearcheology.repository.repository.CommitFileChangeRepository;
import com.codearcheology.repository.repository.CommitRepository;
import com.codearcheology.repository.repository.FileRepository;
import com.codearcheology.repository.repository.RepositoryRepository;
import com.codearcheology.shared.dto.EnrichmentStatusDTO;
import com.codearcheology.shared.dto.RepositoryDTO;
import com.codearcheology.shared.dto.RepositoryHealthDTO;
import com.codearcheology.shared.dto.RepositoryStatusDTO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

@Service
@RequiredArgsConstructor
@Slf4j
public class RepositoryService {

    private final RepositoryRepository repositoryRepository;
    private final GitIngestionService gitIngestionService;
    private final CommitRepository commitRepository;
    private final FileRepository fileRepository;
    private final CommitFileChangeRepository commitFileChangeRepository;
    private final StorageConfig storageConfig;
    private final EnrichmentService enrichmentService;
    private final TreeSitterParserService treeSitterParserService;

    @org.springframework.beans.factory.annotation.Qualifier("taskExecutor")
    private final java.util.concurrent.Executor taskExecutor;

    @Async("taskExecutor")
    public void analyzeRepository(String repoUrl) {

        String repoName = extractRepoName(repoUrl);

        // 🔥 1️⃣ Deduplication Check
        Optional<Repository> existing = repositoryRepository.findByUrl(repoUrl);

        Repository repository;

        if (existing.isPresent()) {

            repository = existing.get();

            if ("PROCESSING".equals(repository.getStatus())) {
                log.warn("Repository already being processed: {}", repoUrl);
                return;
            }

            if ("COMPLETED".equals(repository.getStatus())) {
                log.info("Repository already analyzed, re-analyzing: {}", repoUrl);
                // Allow re-analysis - update status to PROCESSING
            }

            // Reuse existing repository record
            repository.setStatus("PROCESSING");
            repository.setUpdatedAt(LocalDateTime.now());
            repository = repositoryRepository.save(repository);

        } else {

            // 🔥 2️⃣ Create initial record
            repository = new Repository();
            repository.setUrl(repoUrl);
            repository.setName(repoName);
            repository.setStatus("PROCESSING");
            repository.setCreatedAt(LocalDateTime.now());
            repository.setUpdatedAt(LocalDateTime.now());

            repository = repositoryRepository.save(repository);
        }

        // 🔥 Determine if this is first ingestion or refresh
        Repository repo = repositoryRepository.findById(repository.getId())
                .orElseThrow();

        if (repo.getTotalCommits() == null || repo.getTotalCommits() == 0) {
            repo.setStatus("PROCESSING");
            log.info("First ingestion for repository: {}", repoName);
        } else {
            repo.setStatus("UPDATING");
            log.info("Refreshing repository: {} (existing commits: {})", repoName, repo.getTotalCommits());
        }

        repositoryRepository.save(repo);

        long startTime = System.currentTimeMillis();

        try {

            // 🔥 Save clone path to database early for async tasks (URL-based path for
            // cloud safety)
            String clonePath = gitIngestionService.getStoragePath(repoUrl);
            repo.setClonePath(clonePath);
            repositoryRepository.save(repo);
            log.info("Clone path saved: {}", clonePath);

            List<CompletableFuture<Void>> pipelineTasks = new CopyOnWriteArrayList<>();

            Runnable onCommitsIngested = () -> {
                log.info("Commits ingested. Forking AST Parse and Enrichment workers in parallel.");

                // Module 2 Step 3: HEAD-First AST Parse
                pipelineTasks.add(CompletableFuture.runAsync(() -> {
                    try (Git git = Git.open(Path.of(clonePath).toFile())) {
                        treeSitterParserService.parseHeadCommit(git.getRepository(), repo.getId());
                        log.info("HEAD-first AST parse completed for {}", repoName);
                    } catch (Exception astEx) {
                        log.warn("AST parse failed (non-fatal): {}", astEx.getMessage());
                    }
                }, taskExecutor));

                // 🔥 Trigger enrichment: fetch and save PRs & Issues from GitHub
                String[] ownerRepo = extractOwnerAndRepo(repoUrl);
                if (ownerRepo != null) {
                    pipelineTasks.add(CompletableFuture.runAsync(() -> {
                        try {
                            enrichmentService.ingestRepositoryMetadata(ownerRepo[0], ownerRepo[1], repo.getId());
                        } catch (Exception e) {
                            log.error("Enrichment failed: {}", e.getMessage());
                        }
                    }, taskExecutor));
                }
            };

            // 🔥 3️⃣ Trigger ingestion (Diffs scan inside processRepository while AST and
            // Enrichment run parallel)
            gitIngestionService.processRepository(repoUrl, repo.getId(), onCommitsIngested);

            // Wait for both Enrichment and AST parsing branches to resolve before marking
            // as fully matched
            CompletableFuture.allOf(pipelineTasks.toArray(new CompletableFuture[0])).join();

            // 🔥 4️⃣ Update commit count
            long totalCommits = commitRepository.countByRepositoryId(repo.getId());

            long endTime = System.currentTimeMillis();
            long durationMs = endTime - startTime;

            double durationSeconds = durationMs / 1000.0;
            double commitsPerSecond = durationSeconds > 0
                    ? totalCommits / durationSeconds
                    : totalCommits;

            // 🔥 Reload a FRESH entity before the final save. Enrichment runs in
            // parallel and writes enrichment_status / pr_count / issue_count directly
            // to the DB via @Modifying queries (bypassing the persistence context).
            // The original `repo` object is stale (PENDING/0/0), so saving it would
            // clobber the enrichment data. Reload fresh and update only commit stats.
            Repository finalRepo = repositoryRepository.findById(repo.getId()).orElseThrow();
            finalRepo.setTotalCommits((int) totalCommits);
            finalRepo.setStatus("COMPLETED");
            finalRepo.setLastAnalyzedAt(LocalDateTime.now());
            finalRepo.setLastAccessedAt(LocalDateTime.now());
            finalRepo.setUpdatedAt(LocalDateTime.now());

            repositoryRepository.save(finalRepo);

            log.info("====================================");
            log.info("Analysis completed for {}", repoName);
            log.info("Total commits: {}", totalCommits);
            log.info("Time taken: {} seconds", String.format("%.2f", durationSeconds));
            log.info("Speed: {} commits/second", String.format("%.2f", commitsPerSecond));
            // Parallel enrichment triggered earlier via onCommitsIngested callback

        } catch (Exception e) {

            // Reload fresh to avoid clobbering any enrichment data already persisted.
            Repository failedRepo = repositoryRepository.findById(repo.getId()).orElse(repo);
            failedRepo.setStatus("FAILED");
            failedRepo.setUpdatedAt(LocalDateTime.now());
            repositoryRepository.save(failedRepo);

            log.error("Analysis failed for {}: {}", repoName, e.getMessage(), e);
        }
    }

    private String extractRepoName(String url) {

        if (url == null || !url.contains("/")) {
            return "unknown-repo";
        }

        String[] parts = url.split("/");
        return parts[parts.length - 1].replace(".git", "");
    }

    private String[] extractOwnerAndRepo(String url) {
        // Handles: https://github.com/owner/repo.git or https://github.com/owner/repo
        if (url == null || !url.contains("github.com")) {
            return null;
        }

        try {
            String path = url.replace("https://github.com/", "").replace(".git", "");
            String[] parts = path.split("/");
            if (parts.length >= 2) {
                return new String[] { parts[0], parts[1] };
            }
        } catch (Exception e) {
            log.warn("Failed to extract owner/repo from URL: {}", url);
        }
        return null;
    }

    public List<RepositoryDTO> getAllRepositories() {
        return repositoryRepository.findAll()
                .stream()
                .map(this::mapToDTO)
                .toList();
    }

    private RepositoryDTO mapToDTO(Repository repository) {

        RepositoryDTO dto = new RepositoryDTO();
        dto.setId(repository.getId());
        dto.setUrl(repository.getUrl());
        dto.setName(repository.getName());
        dto.setStatus(repository.getStatus());
        dto.setTotalCommits(repository.getTotalCommits());
        dto.setEnrichmentStatus(repository.getEnrichmentStatus());
        dto.setPrCount(repository.getPrCount());
        dto.setIssueCount(repository.getIssueCount());

        return dto;
    }

    /**
     * Returns a rich enrichment-status snapshot for a single repository.
     * Intended for the polling endpoint GET
     * /api/repositories/{id}/enrichment-status.
     */
    public EnrichmentStatusDTO getEnrichmentStatus(Long id) {

        Repository repository = repositoryRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Repository not found with id: " + id));

        String message = switch (repository.getEnrichmentStatus() != null
                ? repository.getEnrichmentStatus()
                : com.codearcheology.analysis.enums.EnrichmentStatus.PENDING) {
            case PENDING -> "Enrichment has not started yet. Waiting for Git ingestion to complete.";
            case FETCHING_PRS -> "Fetching Pull Requests from GitHub API...";
            case FETCHING_ISSUES -> "Pull Requests saved. Now fetching Issues from GitHub API...";
            case LINKING -> "PRs and Issues saved. Running commit-to-PR/Issue linking...";
            case COMPLETED -> String.format("Enrichment complete. %d PRs and %d Issues indexed.",
                    repository.getPrCount() != null ? repository.getPrCount() : 0,
                    repository.getIssueCount() != null ? repository.getIssueCount() : 0);
            case PARTIAL -> String.format("Enrichment completed with partial data. %d PRs and %d Issues indexed. " +
                    "Some data may be missing due to API errors. Check logs for details.",
                    repository.getPrCount() != null ? repository.getPrCount() : 0,
                    repository.getIssueCount() != null ? repository.getIssueCount() : 0);
            case FAILED -> "Enrichment encountered an error. Check application logs for details.";
        };

        return EnrichmentStatusDTO.builder()
                .repositoryId(repository.getId())
                .repositoryName(repository.getName())
                .enrichmentStatus(repository.getEnrichmentStatus())
                .enrichmentStartedAt(repository.getEnrichmentStartedAt())
                .enrichmentCompletedAt(repository.getEnrichmentCompletedAt())
                .prCount(repository.getPrCount() != null ? repository.getPrCount() : 0)
                .issueCount(repository.getIssueCount() != null ? repository.getIssueCount() : 0)
                .message(message)
                .build();
    }

    /**
     * Checks if a repository's enrichment can be re-triggered.
     * Returns true for FAILED or PARTIAL states (retriable conditions).
     *
     * @param repoId The repository ID to check
     * @return true if enrichment can be re-run, false otherwise
     */
    public boolean canReIngest(Long repoId) {
        return repositoryRepository.findById(repoId)
                .map(repo -> {
                    com.codearcheology.analysis.enums.EnrichmentStatus status = repo.getEnrichmentStatus();
                    return status == com.codearcheology.analysis.enums.EnrichmentStatus.FAILED
                            || status == com.codearcheology.analysis.enums.EnrichmentStatus.PARTIAL;
                })
                .orElse(false);
    }

    public RepositoryStatusDTO getRepositoryStatus(Long id) {

        Repository repository = repositoryRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Repository not found with id: " + id));

        RepositoryStatusDTO dto = new RepositoryStatusDTO();
        dto.setId(repository.getId());
        dto.setStatus(repository.getStatus());
        dto.setTotalCommits(repository.getTotalCommits());

        return dto;
    }

    public RepositoryDTO getRepositoryById(Long id) {

        Repository repository = repositoryRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Repository not found with id: " + id));

        return mapToDTO(repository);
    }

    public void deleteRepository(Long id) {

        Repository repository = repositoryRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Repository not found with id: " + id));

        // 🔥 Clean up filesystem storage before deleting from DB
        if (repository.getClonePath() != null && !repository.getClonePath().isEmpty()) {
            try {
                Path storePath = Path.of(repository.getClonePath());
                if (Files.exists(storePath)) {
                    FileSystemUtils.deleteRecursively(storePath.toFile());
                    log.info("Storage directory deleted: {}", repository.getClonePath());
                }
            } catch (Exception e) {
                log.warn("Could not delete storage directory {}: {}", repository.getClonePath(), e.getMessage());
                // Non-fatal — continue with DB deletion
            }
        }

        // Delete from database (cascades to commits, files, changes)
        repositoryRepository.delete(repository);

        log.info("Repository deleted successfully (DB + filesystem): {}", repository.getName());
    }

    @Async("taskExecutor")
    public void refreshRepository(Long repositoryId) {

        Repository repo = repositoryRepository.findById(repositoryId)
                .orElseThrow(() -> new RuntimeException("Repository not found"));

        String repoName = repo.getName();

        repo.setStatus("UPDATING");
        repo.setUpdatedAt(LocalDateTime.now());
        repositoryRepository.save(repo);

        log.info("Starting refresh for repository: {} (existing commits: {})",
                repoName, repo.getTotalCommits());

        long startTime = System.currentTimeMillis();

        try {
            // 🔥 Step 1: Capture the old sync time BEFORE anything runs
            LocalDateTime lastSync = repo.getLastMetadataSync();
            if (lastSync == null) {
                // First-time delta — fall back to when we originally cloned the repo
                lastSync = repo.getCreatedAt();
                log.info("No previous metadata sync found for {}. Falling back to createdAt: {}", repoName, lastSync);
            }

            // 🔥 Ensure clone path is saved (in case it wasn't set during initial
            // ingestion)
            if (repo.getClonePath() == null || repo.getClonePath().isEmpty()) {
                String clonePath = gitIngestionService.getStoragePath(repo.getUrl());
                repo.setClonePath(clonePath);
                log.info("Clone path saved during refresh: {}", clonePath);
            }

            List<CompletableFuture<Void>> pipelineTasks = new CopyOnWriteArrayList<>();

            final LocalDateTime finalLastSync = lastSync;

            Runnable onCommitsIngested = () -> {
                log.info("Commits refreshed. Forking AST Parse and Enrichment delta workers in parallel.");
                // Module 2 Step 3: HEAD-First AST Parse (re-parse on refresh)
                pipelineTasks.add(CompletableFuture.runAsync(() -> {
                    try (Git git = Git.open(Path.of(repo.getClonePath()).toFile())) {
                        treeSitterParserService.parseHeadCommit(git.getRepository(), repositoryId);
                        log.info("HEAD-first AST parse completed for {}", repo.getName());
                    } catch (Exception astEx) {
                        log.warn("AST parse failed during refresh (non-fatal): {}", astEx.getMessage());
                    }
                }, taskExecutor));

                String[] ownerRepo = extractOwnerAndRepo(repo.getUrl());
                if (ownerRepo != null) {
                    pipelineTasks.add(CompletableFuture.runAsync(() -> {
                        try {
                            enrichmentService.refreshEnrich(ownerRepo[0], ownerRepo[1], repositoryId, finalLastSync);
                        } catch (Exception e) {
                            log.error("Refresh Enrichment failed: {}", e.getMessage());
                        }
                    }, taskExecutor));
                }
            };

            // 🔥 Step 2 & 3: Run Git ingestion (JGit) and save new commits
            gitIngestionService.processRepository(repo.getUrl(), repositoryId, onCommitsIngested);

            // Wait for both Enrichment and AST branches
            CompletableFuture.allOf(pipelineTasks.toArray(new CompletableFuture[0])).join();

            long totalCommits = commitRepository.countByRepositoryId(repositoryId);

            long endTime = System.currentTimeMillis();
            long durationMs = endTime - startTime;

            double durationSeconds = durationMs / 1000.0;
            double commitsPerSecond = durationSeconds > 0
                    ? totalCommits / durationSeconds
                    : totalCommits;

            // 🔥 Reload a FRESH entity before the final save so the delta-enrichment
            // columns (status / pr_count / issue_count) written in parallel are not
            // clobbered by the stale `repo` object. Update only commit/sync stats.
            Repository finalRepo = repositoryRepository.findById(repo.getId()).orElseThrow();
            finalRepo.setTotalCommits((int) totalCommits);
            finalRepo.setStatus("COMPLETED");

            // 🔥 Step 8: Update lastMetadataSync NOW (before the GitHub API call)
            // so the window for the NEXT refresh starts from this moment.
            finalRepo.setLastMetadataSync(LocalDateTime.now());
            finalRepo.setLastAnalyzedAt(LocalDateTime.now());
            finalRepo.setLastAccessedAt(LocalDateTime.now());
            finalRepo.setUpdatedAt(LocalDateTime.now());

            repositoryRepository.save(finalRepo);

            log.info("====================================");
            log.info("Refresh completed for {}", repoName);
            log.info("Total commits: {}", totalCommits);
            log.info("Time taken: {} seconds", String.format("%.2f", durationSeconds));
            log.info("Speed: {} commits/second", String.format("%.2f", commitsPerSecond));
            log.info("====================================");

            // Parallel delta enrichment triggered earlier via onCommitsIngested callback

        } catch (Exception e) {

            // Reload fresh to avoid clobbering any enrichment data already persisted.
            Repository failedRepo = repositoryRepository.findById(repo.getId()).orElse(repo);
            failedRepo.setStatus("FAILED");
            failedRepo.setUpdatedAt(LocalDateTime.now());
            repositoryRepository.save(failedRepo);

            log.error("Refresh failed for repo {}: {}", repoName, e.getMessage());
        }
    }

    public void cleanupRepository(Long id) {
        Repository repository = repositoryRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Repository not found with id: " + id));

        log.info("Starting cleanup for repository: {}", repository.getName());

        // Delete from database (cascades to commits, files, changes)
        repositoryRepository.delete(repository);
        log.info("Database records deleted for repository: {}", repository.getName());

        // Delete disk clone
        if (repository.getClonePath() != null && !repository.getClonePath().isEmpty()) {
            try {
                Path clonePath = Path.of(repository.getClonePath());
                if (Files.exists(clonePath)) {
                    FileSystemUtils.deleteRecursively(clonePath);
                    log.info("Disk clone deleted: {}", clonePath);
                } else {
                    log.warn("Clone path does not exist: {}", clonePath);
                }
            } catch (IOException e) {
                log.error("Failed to delete disk clone: {}", e.getMessage());
            }
        }

        log.info("Cleanup completed for repository: {}", repository.getName());
    }

    public RepositoryHealthDTO getRepositoryHealth(Long id) {
        Repository repository = repositoryRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Repository not found with id: " + id));

        // Total commits
        Long totalCommits = commitRepository.countByRepositoryId(id);

        // Total files
        Long totalFiles = fileRepository.countByRepositoryId(id);

        // Total file changes
        Long totalFileChanges = commitFileChangeRepository.countByCommit_RepositoryId(id);

        // Contributor count
        Long contributorCount = commitRepository.countDistinctContributorsByRepositoryId(id);

        // Average complexity
        Double avgComplexity = commitRepository.findAvgComplexityByRepositoryId(id);
        if (avgComplexity == null)
            avgComplexity = 0.0;

        // Storage size on disk
        String storageSize = "N/A";
        if (repository.getClonePath() != null && !repository.getClonePath().isEmpty()) {
            try {
                Path clonePath = Path.of(repository.getClonePath());
                if (Files.exists(clonePath)) {
                    long sizeInBytes = Files.walk(clonePath)
                            .filter(Files::isRegularFile)
                            .mapToLong(path -> {
                                try {
                                    return Files.size(path);
                                } catch (IOException e) {
                                    return 0;
                                }
                            })
                            .sum();
                    storageSize = formatBytes(sizeInBytes);
                }
            } catch (IOException e) {
                log.error("Failed to calculate storage size: {}", e.getMessage());
            }
        }

        return RepositoryHealthDTO.builder()
                .totalCommits(totalCommits)
                .totalFiles(totalFiles)
                .totalFileChanges(totalFileChanges)
                .storageSizeOnDisk(storageSize)
                .lastAnalyzed(repository.getLastAnalyzedAt())
                .lastAccessed(repository.getLastAccessedAt())
                .ingestionMode("FULL") // TODO: Store this in DB
                .status(repository.getStatus())
                .contributorCount(contributorCount.intValue())
                .avgComplexityScore(avgComplexity)
                .build();
    }

    private String formatBytes(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        int exp = (int) (Math.log(bytes) / Math.log(1024));
        String pre = "KMGTPE".charAt(exp - 1) + "";
        return String.format("%.2f %sB", bytes / Math.pow(1024, exp), pre);
    }

}
