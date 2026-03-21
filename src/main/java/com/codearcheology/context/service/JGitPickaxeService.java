package com.codearcheology.context.service;

import com.codearcheology.context.dto.ContextQuery;
import com.codearcheology.context.dto.ScoredCommit;
import com.codearcheology.repository.repository.RepositoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.AndRevFilter;
import org.eclipse.jgit.revwalk.filter.CommitTimeRevFilter;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@Slf4j
@RequiredArgsConstructor
public class JGitPickaxeService {

    private final RepositoryRepository repositoryRepository;

    private static final int MAX_RESULTS = 50;

    public List<ScoredCommit> search(Long repositoryId, List<String> searchStrings, ContextQuery query) {
        return search(repositoryId, searchStrings, query, new AtomicBoolean(false));
    }

    public List<ScoredCommit> search(Long repositoryId, List<String> searchStrings, ContextQuery query, AtomicBoolean cancelled) {
        if (searchStrings == null || searchStrings.isEmpty()) return List.of();

        com.codearcheology.repository.entity.Repository dbRepo =
                repositoryRepository.findById(repositoryId).orElse(null);
        if (dbRepo == null || dbRepo.getClonePath() == null) return List.of();

        File repoDir = new File(dbRepo.getClonePath());
        if (!repoDir.exists()) return List.of();

        List<ScoredCommit> results = new ArrayList<>();

        try (Repository gitRepo = new FileRepositoryBuilder()
                .setGitDir(repoDir).readEnvironment().build();
             RevWalk revWalk = new RevWalk(gitRepo)) {

            ObjectId head = gitRepo.resolve("HEAD");
            if (head == null) return List.of();

            revWalk.markStart(revWalk.parseCommit(head));

            List<RevFilter> filters = new ArrayList<>();
            if (query.getDateFrom() != null) {
                filters.add(CommitTimeRevFilter.after(
                        Date.from(query.getDateFrom().atZone(ZoneId.systemDefault()).toInstant())));
            }
            if (query.getDateTo() != null) {
                filters.add(CommitTimeRevFilter.before(
                        Date.from(query.getDateTo().atZone(ZoneId.systemDefault()).toInstant())));
            }
            if (filters.size() == 1) {
                revWalk.setRevFilter(filters.get(0));
            } else if (filters.size() > 1) {
                revWalk.setRevFilter(AndRevFilter.create(filters));
            }

            try (DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                df.setRepository(gitRepo);

                for (RevCommit commit : revWalk) {
                    if (cancelled.get() || Thread.currentThread().isInterrupted()) break;
                    if (commit.getParentCount() == 0) continue;

                    RevCommit parent = revWalk.parseCommit(commit.getParent(0).getId());
                    List<DiffEntry> diffs = df.scan(parent.getTree(), commit.getTree());

                    boolean found = false;
                    for (DiffEntry diff : diffs) {
                        if (found) break;
                        String path = diff.getNewPath();

                        if (query.getDirectoryBounds() != null && !query.getDirectoryBounds().isEmpty()) {
                            boolean inBounds = query.getDirectoryBounds().stream().anyMatch(path::startsWith);
                            if (!inBounds) continue;
                        }

                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        try (DiffFormatter contentDf = new DiffFormatter(out)) {
                            contentDf.setRepository(gitRepo);
                            contentDf.format(diff);
                        }
                        String diffText = out.toString(StandardCharsets.UTF_8);

                        for (String searchStr : searchStrings) {
                            if (diffText.contains(searchStr)) {
                                results.add(mapCommitToScored(commit));
                                found = true;
                                break;
                            }
                        }
                    }

                    if (results.size() >= MAX_RESULTS) break;
                }
            }
        } catch (Exception e) {
            log.warn("Pickaxe search failed for repo {}: {}", repositoryId, e.getMessage());
        }

        return results;
    }

    private ScoredCommit mapCommitToScored(RevCommit commit) {
        return ScoredCommit.builder()
                .commitHash(commit.getName())
                .commitMessage(commit.getShortMessage())
                .authorName(commit.getAuthorIdent().getName())
                .commitDate(commit.getAuthorIdent().getWhen()
                        .toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime())
                .lexicalScore(0.1)
                .build();
    }
}
