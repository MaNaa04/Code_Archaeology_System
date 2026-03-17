package com.codearcheology.repository.service;

import com.codearcheology.repository.entity.CommitFileChange;
import com.codearcheology.repository.repository.CommitFileChangeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.File;
import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class DiffBackfillJob {

    private final CommitFileChangeRepository fileChangeRepository;
    private final com.codearcheology.repository.repository.RepositoryRepository repoRepository;

    // Batch size of 200 prevents memory bloat
    private static final int BATCH_SIZE = 200;

    @Transactional
    public int processNextBatch() {
        Pageable limit = PageRequest.of(0, BATCH_SIZE);
        List<CommitFileChange> batch = fileChangeRepository.findByDiffComputedFalseOrderByIdAsc(limit);

        if (batch.isEmpty()) {
            return 0; // Nothing left to process!
        }

        log.info("Processing diff backfill batch of {} records...", batch.size());

        for (CommitFileChange change : batch) {
            try {
                computeDiffMetrics(change);
            } catch (Exception e) {
                log.warn("Failed to compute diff for change ID {}: {}", change.getId(), e.getMessage());
                // We still mark it as computed so the job doesn't get stuck in an infinite loop on a bad record
                change.setLinesAdded(0);
                change.setLinesDeleted(0);
            }
            change.setDiffComputed(true);
        }

        fileChangeRepository.saveAll(batch);
        return batch.size();
    }

    private void computeDiffMetrics(CommitFileChange change) throws Exception {
        com.codearcheology.repository.entity.Repository dbRepo = change.getCommit().getRepository();
        File repoDir = new File(dbRepo.getClonePath());

        if (!repoDir.exists()) {
            throw new RuntimeException("Git clone not found at " + dbRepo.getClonePath());
        }

        try (Git git = Git.open(repoDir);
             org.eclipse.jgit.lib.Repository repository = git.getRepository();
             RevWalk revWalk = new RevWalk(repository);
             DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {

            df.setRepository(repository);

            String targetPath = change.getNewPath() != null ? change.getNewPath() : change.getOldPath();
            if (targetPath != null) {
                // 1. Convert Windows backslashes to Git forward slashes
                targetPath = targetPath.replace("\\", "/");
                // 2. Remove leading slashes
                if (targetPath.startsWith("/")) {
                    targetPath = targetPath.substring(1);
                }
            }

            df.setPathFilter(PathFilter.create(targetPath));

            ObjectId commitId = repository.resolve(change.getCommit().getCommitHash());
            RevCommit currentCommit = revWalk.parseCommit(commitId);

            if (currentCommit.getParentCount() == 0) {
                return; // Initial commit has no parent to compare against
            }

            RevCommit parentCommit = revWalk.parseCommit(currentCommit.getParent(0).getId());

            List<DiffEntry> diffs = df.scan(parentCommit.getTree(), currentCommit.getTree());

            int linesAdded = 0;
            int linesDeleted = 0;

            for (DiffEntry diff : diffs) {
                EditList edits = df.toFileHeader(diff).toEditList();
                for (Edit edit : edits) {
                    linesAdded += edit.getLengthB();   // Lines inserted
                    linesDeleted += edit.getLengthA(); // Lines removed
                }
            }

            // 🔥 NEW: Log the math so we can see it working!
            log.info("File: {} -> +{} / -{}", targetPath, linesAdded, linesDeleted);

            change.setLinesAdded(linesAdded);
            change.setLinesDeleted(linesDeleted);
        }
    }

    @Async
    public void triggerBackgroundProcessing() {
        log.info("Auto-triggering background diff computation...");
        int processed;
        int totalProcessed = 0;

        do {
            processed = processNextBatch();
            totalProcessed += processed;
        } while (processed > 0);

        log.info("Background diff computation complete! Total rows processed: {}", totalProcessed);
    }
}