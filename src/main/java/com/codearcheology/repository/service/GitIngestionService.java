package com.codearcheology.repository.service;

import com.codearcheology.config.StorageConfig;
import com.codearcheology.repository.entity.Commit;
import com.codearcheology.repository.entity.CommitFileChange;
import com.codearcheology.repository.entity.FileEntity;
import com.codearcheology.repository.ingestion.IngestionMode;
import com.codearcheology.repository.repository.CommitRepository;
import com.codearcheology.repository.repository.FileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;
import org.eclipse.jgit.transport.RefSpec;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Files;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.lib.ObjectId;


import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;


@Service
@Slf4j
@RequiredArgsConstructor
public class GitIngestionService {
    private final FileChangeBatchService fileChangeBatchService;
    private final CommitRepository commitRepository;
    private final CommitBatchService commitBatchService;
    private final FileRepository fileRepository;
    private final StorageConfig storageConfig;
    @Qualifier("diffExecutor")
    private final Executor diffExecutor;

  

    @Value("${ingestion.diff.chunk-size:1000}")
    private int diffChunkSize;

    private static final int FULL_THRESHOLD = 50_000;
    private static final int SMART_THRESHOLD = 300_000;
    private static final int COUNT_LIMIT = 350_000; // early stop for huge repos



    /**
     * Returns the storage path for a repository URL without creating it.
     * Use this to set the clone path in database before actual cloning.
     */
    public String getStoragePath(String repoUrl) {
        return computeStoragePath(repoUrl).toString();
    }

    /**
     * Creates storage directory using a hash of the normalized URL.
     * This ensures the same URL always maps to the same directory,
     * regardless of database ID - making it cloud-safe and idempotent.
     * 
     * NOTE: Does NOT create the directory on disk — lets JGit create it during clone.
     */
    public Path computeStoragePath(String repoUrl) {

        Path root = Path.of(storageConfig.getPath());

        // Use URL hash for path - deterministic and collision-resistant
        String urlHash = generateUrlHash(repoUrl);
        return root.resolve(urlHash);
    }

    /**
     * Generates a short, filesystem-safe hash from the repository URL.
     * Example: "github.com/netdata/netdata" → "netdata-netdata-a1b2c3d4"
     */
    private String generateUrlHash(String repoUrl) {
        String normalized = normalizeGitUrl(repoUrl);

        // Extract owner/repo for readability (e.g., "netdata-netdata")
        String[] parts = normalized.split("/");
        String readablePart = parts.length >= 2
            ? parts[parts.length - 2] + "-" + parts[parts.length - 1]
            : parts[parts.length - 1];

        // Add short hash suffix for uniqueness (handles edge cases)
        String hash = Integer.toHexString(normalized.hashCode());

        // Sanitize for filesystem (remove special chars)
        readablePart = readablePart.replaceAll("[^a-zA-Z0-9-]", "_");

        return readablePart + "-" + hash;
    }

    private boolean isValidBareRepository(File repoFolder) {
    boolean hasHead    = new File(repoFolder, "HEAD").isFile();
    boolean hasConfig  = new File(repoFolder, "config").isFile();
    boolean hasObjects = new File(repoFolder, "objects").isDirectory();
    boolean hasRefs    = new File(repoFolder, "refs").isDirectory();

    if (!hasHead || !hasConfig) {
        log.warn("Incomplete bare repo at {}. Missing: {}{}",
            repoFolder,
            hasHead    ? "" : "HEAD ",
            hasConfig  ? "" : "config");
    }

    return hasHead && hasConfig && hasObjects && hasRefs;
}


    public Git cloneRepositoryBare(String repoUrl, Path repoDir) throws GitAPIException, IOException {

        File repoFolder = repoDir.toFile();

        // Define the magic RefSpec that tells Git to download hidden GitHub PRs
        RefSpec prRefSpec = new RefSpec("+refs/pull/*/head:refs/pull/*");

        if (repoFolder.exists() && repoFolder.list() != null && repoFolder.list().length > 0) {

            // STEP 1: Validate structure BEFORE trying to open
            if (!isValidBareRepository(repoFolder)) {
                throw new IllegalStateException(String.format(
                        "Repository directory exists but is incomplete (likely an interrupted clone). " +
                                "Critical files (HEAD, config) are missing. " +
                                "Please manually delete this directory and retry ingestion.%n" +
                                "Directory: %s",
                        repoFolder.getAbsolutePath()
                ));
            }

            // STEP 2: Structure is valid — now try opening it
            log.info("Opening existing repository at {}", repoDir);
            Git git;
            try {
                git = Git.open(repoFolder);
            } catch (Exception e) {
                throw new IllegalStateException(String.format(
                        "Repository directory looks structurally valid but JGit could not open it. " +
                                "It may be corrupted in a non-obvious way. " +
                                "Please manually delete and retry.%n" +
                                "Directory: %s%nCause: %s",
                        repoFolder.getAbsolutePath(), e.getMessage()
                ), e);
            }

            // STEP 3: Verify the remote URL matches what was requested
            String existingRemoteUrl = git.getRepository()
                    .getConfig()
                    .getString("remote", "origin", "url");

            if (existingRemoteUrl == null || existingRemoteUrl.isBlank()) {
                git.close();
                throw new IllegalStateException(String.format(
                        "Repository has no remote URL configured in its config file. " +
                                "Please manually delete this directory and retry.%n" +
                                "Directory: %s",
                        repoFolder.getAbsolutePath()
                ));
            }

            String normalizedExisting  = normalizeGitUrl(existingRemoteUrl);
            String normalizedRequested = normalizeGitUrl(repoUrl);

            if (!normalizedExisting.equals(normalizedRequested)) {
                git.close();
                throw new IllegalStateException(String.format(
                        "Repository URL mismatch. The existing clone belongs to a different repository.%n" +
                                "Existing:  %s%n" +
                                "Requested: %s%n" +
                                "Please manually delete this directory and retry.%n" +
                                "Directory: %s",
                        existingRemoteUrl, repoUrl, repoFolder.getAbsolutePath()
                ));
            }

            // ✅ All checks passed — fetch latest changes AND the hidden PRs
            log.info("Fetching latest changes and PR metadata from remote...");
            try {
                git.fetch()
                        .setRefSpecs(
                                new RefSpec("+refs/heads/*:refs/heads/*"), // Keep normal branches updating
                                new RefSpec("+refs/tags/*:refs/tags/*"),   // Keep normal tags updating
                                prRefSpec                                  // Download the hidden PRs!
                        )
                        .call();
            } catch (GitAPIException e) {
                git.close();
                throw e;
            }
            return git;
        }

        // Fresh clone (directory doesn't exist yet)
        log.info("Cloning repository and fetching PR metadata: {}", repoUrl);

        // We use fetch instead of clone here to get fine-grained control over RefSpecs
        Git git = Git.init().setDirectory(repoFolder).setBare(true).call();

        // Set the remote URL
        git.getRepository().getConfig().setString("remote", "origin", "url", repoUrl);
        git.getRepository().getConfig().save();

        // Fetch everything, including the hidden PRs
        git.fetch()
                .setRemote("origin")
                .setRefSpecs(
                        new RefSpec("+refs/heads/*:refs/heads/*"),
                        new RefSpec("+refs/tags/*:refs/tags/*"),
                        prRefSpec                                  // Download the hidden PRs!
                )
                .call();

        return git;
    }

    

    public void processRepository(String repoUrl, Long repositoryId, Runnable onCommitsIngested) throws Exception {

        // 🔥 Compute path WITHOUT creating directory — let JGit create it during clone
        Path repoDir = computeStoragePath(repoUrl);
        
        // Ensure parent root directory exists (but not the repo directory itself)
        Path root = Path.of(storageConfig.getPath());
        if (!Files.exists(root)) {
            Files.createDirectories(root);
        }

        try (Git git = cloneRepositoryBare(repoUrl, repoDir)) {

            // 🔥 Branch detection disabled - saves 1-2 minutes for multi-branch repos
            // For large repos, walking entire history per branch is prohibitively expensive
            // Branch name defaults to "main" or can be stored separately if needed
            Map<String, String> commitToBranchMap = new HashMap<>();

            ObjectId head = git.getRepository().resolve("HEAD");

            if (head == null) {
                log.warn("Repository has no HEAD");
                return;
            }

            // 🔥 Incremental Ingestion — Find latest stored commit
            Optional<Commit> latestStoredCommitOpt =
                    commitRepository.findTopByRepositoryIdOrderByCommitDateDesc(repositoryId);

            String latestStoredHash = latestStoredCommitOpt
                    .map(Commit::getCommitHash)
                    .orElse(null);

            if (latestStoredHash != null) {
                log.info("Incremental ingestion mode: stopping at commit {}", latestStoredHash.substring(0, 8));
            } else {
                log.info("Full ingestion mode: processing entire history");
            }

            // 🔥 STEP 1 — Collect commits first (single walk)
            List<RevCommit> commitList = new ArrayList<>();
            try (RevWalk revWalk = new RevWalk(git.getRepository())) {
                RevCommit rootCommit = revWalk.parseCommit(head);
                revWalk.markStart(rootCommit);

                for (RevCommit commit : revWalk) {

                    // 🔥 If refresh mode and we hit existing commit → STOP WALK
                    if (latestStoredHash != null &&
                        commit.getName().equals(latestStoredHash)) {

                        log.info("Reached existing commit {} - stopping incremental walk",
                                latestStoredHash.substring(0, 8));
                        break;
                    }

                    if (commitList.size() >= COUNT_LIMIT) {
                        break;
                    }

                    commitList.add(commit);
                }
            }

            // 🔥 STEP 1.5 — Decide mode AFTER collection and apply filtering
            IngestionMode mode = commitList.size() < FULL_THRESHOLD ? IngestionMode.FULL
                               : commitList.size() < SMART_THRESHOLD ? IngestionMode.SMART
                               : IngestionMode.ARCHITECTURE;

            log.info("Estimated commit count: {}, Selected ingestion mode: {}", commitList.size(), mode);

            if (mode == IngestionMode.ARCHITECTURE) {
                commitList = commitList.stream()
                        .filter(c -> c.getParentCount() > 1)
                        .collect(Collectors.toList());
            } else if (mode == IngestionMode.SMART) {
                List<RevCommit> sampled = new ArrayList<>();
                for (int i = 0; i < commitList.size(); i++) {
                    if (i % 5 == 0) {
                        sampled.add(commitList.get(i));
                    }
                }
                commitList = sampled;
            }

            log.info("New commits detected: {}", commitList.size());

            // Skip ingestion if no new commits
            if (commitList.isEmpty()) {
                log.info("No new commits to process - repository is up to date");
                return;
            }

            log.info("Total commits found: {}", commitList.size());

            // 🔥 STEP 2 — Save commits and capture returned entities (NO DB reload)
            List<Commit> savedCommits = commitBatchService.saveCommitsInBatches(
                    repositoryId,
                    commitList,
                    commitToBranchMap
            );

            // 🔥 STEP 2.5 — Build commit cache from returned commits (zero DB queries)
            Map<String, Commit> commitCache =
                    savedCommits.stream()
                            .collect(Collectors.toMap(
                                    Commit::getCommitHash,
                                    c -> c
                            ));

            log.info("Commit cache initialized with {} commits", commitCache.size());

            // 🔥 STEP 2.6 — Preload file cache ONCE (avoid reloading per commit)
            Map<String, FileEntity> fileCache = fileRepository.findByRepositoryId(repositoryId)
                    .stream()
                    .collect(Collectors.toConcurrentMap(
                            FileEntity::getFilePath,
                            f -> f,
                            (a, b) -> a
                    ));

            log.info("File cache initialized with {} existing files", fileCache.size());

            // 🔥 STEP 3 — High-Speed Structural Ingestion (No Blobs Needed)
            if (mode == IngestionMode.FULL || mode == IngestionMode.SMART) {

                List<DiffResult> allResults = processDiffsInParallel(commitList, commitCache, git.getRepository());

                // Flush file changes in batches
                final int GLOBAL_BATCH_LIMIT = 3000;
                List<CommitFileChange> globalBuffer = new ArrayList<>();
                List<Commit> modifiedCommits = new ArrayList<>();

                for (DiffResult result : allResults) {
                    globalBuffer.addAll(result.changes());
                    if (result.commit() != null) modifiedCommits.add(result.commit());
                    if (globalBuffer.size() >= GLOBAL_BATCH_LIMIT) {
                        fileChangeBatchService.saveAllChanges(repositoryId, globalBuffer, fileCache);
                        globalBuffer.clear();
                    }
                }
                
                if (!globalBuffer.isEmpty()) {
                    fileChangeBatchService.saveAllChanges(repositoryId, globalBuffer, fileCache);
                }
                
                if (!modifiedCommits.isEmpty()) {
                    // ✅ Batch in chunks of 2000 — don't hold 21k entities dirty then flush all at once
                    partitionList(modifiedCommits, 2000).forEach(batch -> {
                        commitRepository.saveAll(batch);
                        commitRepository.flush();
                    });
                }
                
                log.info("Updated {} commits with churn metrics", modifiedCommits.size());

            } else {
                log.info("ARCHITECTURE mode: Skipping file-level storage");
            }

            // ✅ NOW fire callback — all FileEntity rows committed and visible to parseHeadCommit()
            if (onCommitsIngested != null) {
                onCommitsIngested.run();
            }

        } // Close Git try-with-resources - repository kept for reuse
    }

    record DiffResult(Commit commit, List<CommitFileChange> changes) {}

    private List<DiffResult> processDiffsInParallel(
            List<RevCommit> commitList,
            Map<String, Commit> commitCache,
            org.eclipse.jgit.lib.Repository gitRepo) {

        int cores = Runtime.getRuntime().availableProcessors();
        int chunkSize = Math.max(500, commitList.size() / (cores > 0 ? cores * 2 : 2));
        List<List<RevCommit>> partitions = partitionList(commitList, chunkSize);

        List<CompletableFuture<List<DiffResult>>> futures = partitions.stream()
                .map(chunk -> CompletableFuture.supplyAsync(() -> {
                    List<DiffResult> results = new ArrayList<>();
                    // ✅ Each thread gets its OWN DiffFormatter + RevWalk — thread-safe
                    try (DiffFormatter df = new DiffFormatter(org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE);
                         RevWalk localWalk = new RevWalk(gitRepo)) {
                        df.setRepository(gitRepo);
                        df.setDetectRenames(true);

                        for (RevCommit commit : chunk) {
                            if (commit.getParentCount() == 0) continue;
                            try {
                                RevCommit parent = localWalk.parseCommit(commit.getParent(0).getId());
                                List<DiffEntry> diffs = df.scan(parent.getTree(), commit.getTree());
                                Commit entity = commitCache.get(commit.getName());

                                int totalAdded = 0, totalDeleted = 0;
                                List<CommitFileChange> changes = new ArrayList<>();

                                for (DiffEntry diff : diffs) {
                                    CommitFileChange change = new CommitFileChange();
                                    change.setCommit(entity);
                                    change.setChangeType(diff.getChangeType().name());
                                    change.setOldPath(diff.getOldPath());
                                    change.setNewPath(diff.getNewPath());
                                    try {
                                        EditList edits = df.toFileHeader(diff).toEditList();
                                        int added = 0, deleted = 0;
                                        for (Edit edit : edits) {
                                            added += edit.getLengthB();
                                            deleted += edit.getLengthA();
                                        }
                                        change.setLinesAdded(added);
                                        change.setLinesDeleted(deleted);
                                        totalAdded += added;
                                        totalDeleted += deleted;
                                    } catch (Exception e) {
                                        change.setLinesAdded(0); change.setLinesDeleted(0);
                                    }
                                    changes.add(change);
                                }

                                if (entity != null) {
                                    entity.setComplexityScore(diffs.size());
                                    entity.setLinesAdded(totalAdded);
                                    entity.setLinesDeleted(totalDeleted);
                                }
                                results.add(new DiffResult(entity, changes));
                            } catch (Exception e) {
                                log.warn("Diff failed for {}: {}", commit.getName().substring(0,8), e.getMessage());
                            }
                        }
                    } catch (Exception e) {
                        log.error("Chunk diff processing failed: {}", e.getMessage());
                    }
                    return results;
                }, diffExecutor))
                .collect(Collectors.toList());

        return futures.stream()
                .flatMap(f -> f.join().stream())
                .collect(Collectors.toList());
    }

    private <T> List<List<T>> partitionList(List<T> list, int chunkSize) {
        List<List<T>> partitions = new ArrayList<>();
        if (list == null || list.isEmpty()) return partitions;
        int size = Math.max(1, chunkSize);
        for (int i = 0; i < list.size(); i += size) {
            partitions.add(list.subList(i, Math.min(list.size(), i + size)));
        }
        return partitions;
    }

    /**
     * Normalizes Git URLs for comparison.
     * Handles variations like:
     *   - https://github.com/foo/bar.git
     *   - https://github.com/foo/bar
     *   - git@github.com:foo/bar.git
     * All normalize to: github.com/foo/bar
     */
    private String normalizeGitUrl(String url) {
        if (url == null) return "";
        String normalized = url.toLowerCase().trim();

        // Remove protocol
        normalized = normalized.replaceFirst("^https?://", "");
        normalized = normalized.replaceFirst("^git@", "");

        // Convert SSH format (github.com:user/repo) to path format (github.com/user/repo)
        normalized = normalized.replace(":", "/");

        // Remove .git suffix
        if (normalized.endsWith(".git")) {
            normalized = normalized.substring(0, normalized.length() - 4);
        }

        // Remove trailing slash
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }

        return normalized;
    }

}
