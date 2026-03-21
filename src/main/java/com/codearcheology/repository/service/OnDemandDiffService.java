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
import org.eclipse.jgit.lib.ObjectLoader;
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
    @Transactional(readOnly = true)
    public CommitDiffDTO generateDiff(String commitHash) {
        Commit commit = commitRepository.findByCommitHashWithRepository(commitHash)
                .orElseThrow(() -> new RuntimeException("Commit not found: " + commitHash));
        Repository repository = commit.getRepository();
        if (repository.getClonePath() == null || repository.getClonePath().isEmpty()) {
            throw new RuntimeException("Repository clone path not set.");
        }
        Path clonePath = Path.of(repository.getClonePath());
        if (!Files.exists(clonePath)) {
            throw new RuntimeException("Repository clone not found.");
        }
        try {
            Git git = Git.open(clonePath.toFile());
            CommitDiffDTO diff = computeDiff(git, commitHash);
            repository.setLastAccessedAt(LocalDateTime.now());
            repositoryRepository.save(repository);

            return diff;
        } catch (Exception e) {
            log.error("Failed to generate diff: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to generate diff: " + e.getMessage(), e);
        }
    }
    private CommitDiffDTO computeDiff(Git git, String commitHash) throws Exception {
        try (RevWalk revWalk = new RevWalk(git.getRepository())) {
            ObjectId commitId = git.getRepository().resolve(commitHash);
            if (commitId == null) {
                throw new RuntimeException("Commit not found: " + commitHash);
            }
            RevCommit commit = revWalk.parseCommit(commitId);
            if (commit.getParentCount() == 0) {
                return CommitDiffDTO.builder().commitHash(commitHash).files(new ArrayList<>()).build();
            }
            RevCommit parent = revWalk.parseCommit(commit.getParent(0).getId());
            String parentHash = parent.getName();
            List<CommitDiffDTO.FileDiff> fileDiffs = new ArrayList<>();
            List<DiffEntry> diffs = null;
            try (DiffFormatter diffFormatter = new DiffFormatter(org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE)) {
                diffFormatter.setRepository(git.getRepository());
                diffFormatter.setDetectRenames(true);
                diffs = diffFormatter.scan(parent.getTree(), commit.getTree());
            } catch (org.eclipse.jgit.api.errors.JGitInternalException e) {
                try (DiffFormatter diffFormatter = new DiffFormatter(org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE)) {
                    diffFormatter.setRepository(git.getRepository());
                    diffFormatter.setDetectRenames(false);
                    diffs = diffFormatter.scan(parent.getTree(), commit.getTree());
                }
            }
            for (DiffEntry diff : diffs) {
                String targetPath = diff.getNewPath() != null && !diff.getNewPath().equals("/dev/null")
                        ? diff.getNewPath() : diff.getOldPath();

                // 🔥 GUARDRAIL 1: Path Blocklist
                if (targetPath != null && JitFetcherService.isBlockedPath(targetPath)) {
                    continue;
                }
                // 🔥 GUARDRAILS 2 & 3: Size and Heuristic Check BEFORE generating diff content
                if (diff.getNewId() != null && diff.getNewId().isComplete()) {
                    try {
                        ObjectId objectId = diff.getNewId().toObjectId();
                        ObjectLoader loader = git.getRepository().open(objectId);

                        if (loader.getSize() > JitFetcherService.MAX_FILE_SIZE_BYTES) {
                            log.warn("GUARDRAIL[Size] Skipping diff for massive file: {} ({} bytes)", targetPath, loader.getSize());
                            continue;
                        }
                        byte[] bytes = loader.getCachedBytes((int) JitFetcherService.MAX_FILE_SIZE_BYTES);
                        String content = new String(bytes, StandardCharsets.UTF_8);
                        boolean isMinified = false;
                        for (String line : content.split("\n", 100)) {
                            if (line.length() > JitFetcherService.MAX_LINE_LENGTH) {
                                isMinified = true;
                                break;
                            }
                        }
                        if (isMinified) {
                            log.warn("GUARDRAIL[Heuristic] Skipping diff for minified file: {}", targetPath);
                            continue;
                        }
                    } catch (Exception e) {
                        log.warn("Could not apply guardrails to {}: {}", targetPath, e.getMessage());
                    }
                }
                // If it passes the guardrails, generate the actual diff content
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (DiffFormatter contentFormatter = new DiffFormatter(out)) {
                    contentFormatter.setRepository(git.getRepository());
                    contentFormatter.setDetectRenames(false);
                    contentFormatter.format(diff);
                }
                String diffContent = out.toString(StandardCharsets.UTF_8);
                int linesAdded = 0, linesDeleted = 0;
                for (String line : diffContent.split("\n")) {
                    if (line.startsWith("+") && !line.startsWith("+++")) linesAdded++;
                    else if (line.startsWith("-") && !line.startsWith("---")) linesDeleted++;
                }
                fileDiffs.add(CommitDiffDTO.FileDiff.builder()
                        .oldPath(diff.getOldPath())
                        .newPath(diff.getNewPath())
                        .changeType(diff.getChangeType().name())
                        .diffContent(diffContent)
                        .linesAdded(linesAdded)
                        .linesDeleted(linesDeleted)
                        .build());
            }
            return CommitDiffDTO.builder().commitHash(commitHash).parentHash(parentHash).files(fileDiffs).build();
        }
    }
}