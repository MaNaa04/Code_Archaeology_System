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
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;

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

    private static final int FULL_THRESHOLD = 50_000;
    private static final int SMART_THRESHOLD = 300_000;
    private static final int COUNT_LIMIT = 350_000; // early stop for huge repos



    public Path createStorageDirectory(Long repositoryId) throws IOException {

        Path root = Path.of(storageConfig.getPath());

        if (!Files.exists(root)) {
            Files.createDirectories(root);
        }

        Path repoPath = root.resolve("repo-" + repositoryId);

        if (!Files.exists(repoPath)) {
            Files.createDirectories(repoPath);
        }

        return repoPath;
    }

    public Git cloneRepositoryBare(String repoUrl, Path repoDir)
            throws GitAPIException {

        File repoFolder = repoDir.toFile();

        // ✅ If repo already exists → try to open it
        if (repoFolder.exists() && repoFolder.list() != null && repoFolder.list().length > 0) {
            log.info("Opening existing repository at {}", repoDir);

            try {
                Git git = Git.open(repoFolder);
                log.info("Fetching latest changes from remote...");
                git.fetch().call(); // 🔥 This pulls the new 9th commit down from GitHub!
                return git;
            } catch (Exception e) {
                // 🔥 Self-healing: Corrupted repo detected, delete and reclone
                log.warn("Corrupted repo detected at {}. Recloning...", repoDir);
                try {
                    FileSystemUtils.deleteRecursively(repoFolder);
                    log.info("Corrupted repo deleted, proceeding with fresh clone");
                } catch (Exception deleteEx) {
                    log.error("Failed to delete corrupted repo: {}", deleteEx.getMessage());
                    throw new RuntimeException("Cannot recover from corrupted repository", deleteEx);
                }
            }
        }

        // Clone repository (first time or after corruption cleanup)
        log.info("Cloning repository: {}", repoUrl);

        return Git.cloneRepository()
                .setURI(repoUrl)
                .setDirectory(repoFolder)
                .setBare(true)
                .setCloneAllBranches(false)
                .call();
    }

    public void processRepository(String repoUrl, Long repositoryId) throws Exception {

        Path repoDir = createStorageDirectory(repositoryId);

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

            // 🔥 STEP 0 — Detect ingestion mode BEFORE creating main RevWalk
            IngestionMode mode;
            try (RevWalk modeWalk = new RevWalk(git.getRepository())) {
                mode = detectIngestionMode(modeWalk, head);
                log.info("Selected ingestion mode: {}", mode);
                // Store mode in repository table later (optional)
            }

            try (RevWalk revWalk = new RevWalk(git.getRepository())) {

            RevCommit rootCommit = revWalk.parseCommit(head);
            revWalk.markStart(rootCommit);

            List<RevCommit> commitList = new ArrayList<>();

            // 🔥 STEP 1 — Collect commits with mode-based filtering + incremental stop
            for (RevCommit commit : revWalk) {

                // 🔥 If refresh mode and we hit existing commit → STOP WALK
                if (latestStoredHash != null &&
                    commit.getName().equals(latestStoredHash)) {

                    log.info("Reached existing commit {} - stopping incremental walk",
                            latestStoredHash.substring(0, 8));
                    break;
                }

                if (mode == IngestionMode.ARCHITECTURE) {

                    // Only keep merge commits
                    if (commit.getParentCount() > 1) {
                        commitList.add(commit);
                    }

                } else if (mode == IngestionMode.SMART) {

                    // Skip 4 out of 5 commits (light sampling)
                    if (commitList.size() % 5 == 0) {
                        commitList.add(commit);
                    }

                } else {
                    // FULL mode
                    commitList.add(commit);
                }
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
            Map<String, FileEntity> fileCache =
                    fileRepository
                            .findByRepositoryId(repositoryId)
                            .stream()
                            .collect(Collectors.toMap(
                                    FileEntity::getFilePath,
                                    f -> f
                            ));

            log.info("File cache initialized with {} existing files", fileCache.size());

            // 🔥 STEP 3 — High-Speed Structural Ingestion (No Blobs Needed)
            if (mode == IngestionMode.FULL || mode == IngestionMode.SMART) {

                List<CommitFileChange> globalBuffer = new ArrayList<>();
                List<Commit> modifiedCommits = new ArrayList<>();
                final int GLOBAL_BATCH_LIMIT = 3000;

                try (DiffFormatter df = new DiffFormatter(
                        org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE)) {

                    df.setRepository(git.getRepository());
                    df.setDetectRenames(true);

                    for (RevCommit commit : commitList) {
                        if (commit.getParentCount() == 0) continue;

                        try {
                            RevCommit parent = revWalk.parseCommit(commit.getParent(0).getId());

                            // scan() only compares Tree structures (metadata), not file content
                            List<DiffEntry> diffs = df.scan(parent.getTree(), commit.getTree());

                            Commit commitEntity = commitCache.get(commit.getName());

                            if (commitEntity != null) {
                                commitEntity.setComplexityScore(diffs.size());
                            }

                            int commitTotalAdded = 0;
                            int commitTotalDeleted = 0;

                            for (DiffEntry diff : diffs) {
                                CommitFileChange change = new CommitFileChange();
                                change.setCommit(commitEntity);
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
                                    commitTotalAdded += added;
                                    commitTotalDeleted += deleted;
                                } catch (Exception editEx) {
                                    change.setLinesAdded(0);
                                    change.setLinesDeleted(0);
                                }

                                globalBuffer.add(change);

                                if (globalBuffer.size() >= GLOBAL_BATCH_LIMIT) {
                                    fileChangeBatchService.saveAllChanges(
                                            repositoryId,
                                            globalBuffer,
                                            fileCache
                                    );
                                    globalBuffer.clear();
                                }
                            }

                            if (commitEntity != null) {
                                commitEntity.setLinesAdded(commitTotalAdded);
                                commitEntity.setLinesDeleted(commitTotalDeleted);
                                modifiedCommits.add(commitEntity);
                            }
                        } catch (Exception e) {
                            log.warn("Structural scan failed for commit {}: {}",
                                    commit.getName().substring(0, 8), e.getMessage());
                        }
                    }
                }

                if (!globalBuffer.isEmpty()) {
                    fileChangeBatchService.saveAllChanges(
                            repositoryId,
                            globalBuffer,
                            fileCache
                    );
                }

                if (!modifiedCommits.isEmpty()) {
                    commitRepository.saveAll(modifiedCommits);
                    commitRepository.flush();
                    log.info("Updated {} commits with churn metrics", modifiedCommits.size());
                }

            } else {
                log.info("ARCHITECTURE mode: Skipping file-level storage");
            }

            } // Close RevWalk try-with-resources

        } // Close Git try-with-resources - repository kept for reuse
    }

    private IngestionMode detectIngestionMode(RevWalk walk, ObjectId head) throws IOException {

        walk.markStart(walk.parseCommit(head));

        int count = 0;

        for (RevCommit commit : walk) {
            count++;

            if (count >= COUNT_LIMIT) {
                break; // don't walk millions
            }
        }

        log.info("Estimated commit count: {}", count);

        if (count < FULL_THRESHOLD) {
            return IngestionMode.FULL;
        } else if (count < SMART_THRESHOLD) {
            return IngestionMode.SMART;
        } else {

            return IngestionMode.ARCHITECTURE;
        }
    }



}
