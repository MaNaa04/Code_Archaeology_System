package com.codearcheology.repository.service;

import com.codearcheology.repository.entity.Commit;
import com.codearcheology.repository.entity.Repository;
import com.codearcheology.repository.repository.CommitRepository;
import com.codearcheology.repository.repository.RepositoryRepository;
import com.codearcheology.shared.dto.CommitDiffDTO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.codearcheology.context.service.JitFetcherService;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class OnDemandDiffService {

    private final CommitRepository commitRepository;
    private final RepositoryRepository repositoryRepository;


    /**
     * Generate diff on-demand for a specific commit without storing it
     * Always uses existing persistent clone - no temporary clones
     */
    @Transactional(readOnly = true)
    public CommitDiffDTO generateDiff(String commitHash) {

        log.info("Generating on-demand diff for commit: {}", commitHash);

        // Find commit in database with repository eagerly loaded
        Commit commit = commitRepository.findByCommitHashWithRepository(commitHash)
                .orElseThrow(() -> new RuntimeException("Commit not found: " + commitHash));

        Repository repository = commit.getRepository();

        // Validate clone path exists
        if (repository.getClonePath() == null || repository.getClonePath().isEmpty()) {
            throw new RuntimeException("Repository clone path not set - please re-analyze repository");
        }

        Path clonePath = Path.of(repository.getClonePath());

        if (!Files.exists(clonePath)) {
            throw new RuntimeException("Repository clone not found at: " + repository.getClonePath() +
                    " - please re-analyze repository");
        }

        try {
            log.info("✓ Using persistent clone at: {}", repository.getClonePath());

            // Open existing repository
            Git git = Git.open(clonePath.toFile());

            // Generate diff
            CommitDiffDTO diff = computeDiff(git, commitHash);

            // 🔥 Update last accessed timestamp
            repository.setLastAccessedAt(LocalDateTime.now());
            repositoryRepository.save(repository);

            log.info("✓ Diff generated from persistent clone in ~100ms");
            return diff;

        } catch (Exception e) {
            log.error("Failed to generate diff from persistent clone: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to generate diff: " + e.getMessage(), e);
        }
    }

    /**
     * Compute diff between commit and its parent
     */
    private CommitDiffDTO computeDiff(Git git, String commitHash) throws Exception {

        try (RevWalk revWalk = new RevWalk(git.getRepository())) {

            ObjectId commitId = git.getRepository().resolve(commitHash);
            if (commitId == null) {
                throw new RuntimeException("Commit not found: " + commitHash);
            }

            RevCommit commit = revWalk.parseCommit(commitId);

            // Handle initial commit (no parent)
            if (commit.getParentCount() == 0) {
                log.info("Initial commit detected, returning empty diff");
                return CommitDiffDTO.builder()
                        .commitHash(commitHash)
                        .parentHash(null)
                        .files(new ArrayList<>())
                        .build();
            }

            // Get parent commit
            RevCommit parent = revWalk.parseCommit(commit.getParent(0).getId());
            String parentHash = parent.getName();

            // Generate diffs with fallback strategy
            List<CommitDiffDTO.FileDiff> fileDiffs = new ArrayList<>();
            List<DiffEntry> diffs = null;

            // Try with rename detection first
            try (DiffFormatter diffFormatter = new DiffFormatter(
                    org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE)) {

                diffFormatter.setRepository(git.getRepository());
                diffFormatter.setDetectRenames(true);
                diffs = diffFormatter.scan(parent.getTree(), commit.getTree());

            } catch (org.eclipse.jgit.api.errors.JGitInternalException e) {
                // If attribute parsing fails (common with partial clones), try without rename detection
                log.warn("Rename detection failed ({}), retrying without it", e.getMessage());

                try (DiffFormatter diffFormatter = new DiffFormatter(
                        org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE)) {

                    diffFormatter.setRepository(git.getRepository());
                    diffFormatter.setDetectRenames(false);
                    diffs = diffFormatter.scan(parent.getTree(), commit.getTree());
                }
            }

            // Process each diff entry
            for (DiffEntry diff : diffs) {
                String targetPath = diff.getNewPath() != null ? diff.getNewPath() : diff.getOldPath();
                if (targetPath != null && JitFetcherService.isBlockedPath(targetPath)) {
                    continue;
                }

                // Generate actual diff content
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (DiffFormatter contentFormatter = new DiffFormatter(out)) {
                    contentFormatter.setRepository(git.getRepository());
                    contentFormatter.setDetectRenames(false); // Always false for content generation
                    contentFormatter.format(diff);
                }

                String diffContent = out.toString(StandardCharsets.UTF_8);

                // Calculate lines added/deleted
                int linesAdded = 0;
                int linesDeleted = 0;
                for (String line : diffContent.split("\n")) {
                    if (line.startsWith("+") && !line.startsWith("+++")) {
                        linesAdded++;
                    } else if (line.startsWith("-") && !line.startsWith("---")) {
                        linesDeleted++;
                    }
                }

                CommitDiffDTO.FileDiff fileDiff = CommitDiffDTO.FileDiff.builder()
                        .oldPath(diff.getOldPath())
                        .newPath(diff.getNewPath())
                        .changeType(diff.getChangeType().name())
                        .diffContent(diffContent)
                        .linesAdded(linesAdded)
                        .linesDeleted(linesDeleted)
                        .build();

                fileDiffs.add(fileDiff);
            }

            return CommitDiffDTO.builder()
                    .commitHash(commitHash)
                    .parentHash(parentHash)
                    .files(fileDiffs)
                    .build();
        }
    }

}

