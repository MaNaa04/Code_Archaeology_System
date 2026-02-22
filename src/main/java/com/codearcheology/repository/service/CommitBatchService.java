package com.codearcheology.repository.service;

import com.codearcheology.repository.entity.Commit;
import com.codearcheology.repository.entity.Repository;
import com.codearcheology.repository.repository.CommitRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class CommitBatchService {

    private final CommitRepository commitRepository;
    private final EntityManager entityManager;

    private static final int BATCH_SIZE = 500;

    @Transactional
    public List<Commit> saveCommitsInBatches(
            Long repositoryId,
            List<RevCommit> revCommits,
            Map<String, String> branchMap
    ) {

        List<Commit> buffer = new ArrayList<>();
        List<Commit> allSavedCommits = new ArrayList<>(); // Collect all saved commits

        Repository repositoryRef =
                entityManager.getReference(Repository.class, repositoryId);

        for (RevCommit revCommit : revCommits) {

            Commit commit = new Commit();

            // Proper FK mapping
            commit.setRepository(repositoryRef);

            commit.setCommitHash(revCommit.getName());
            commit.setShortHash(revCommit.abbreviate(7).name());
            commit.setCommitMessage(revCommit.getFullMessage());

            // 🔥 Commit Classification
            String message = revCommit.getFullMessage().toLowerCase();

            if (message.contains("fix") || message.contains("bug")) {
                commit.setCommitType("BUG_FIX");
            } else if (message.contains("refactor")) {
                commit.setCommitType("REFACTOR");
            } else if (message.contains("feat") || message.contains("feature")) {
                commit.setCommitType("FEATURE");
            } else if (message.contains("test")) {
                commit.setCommitType("TEST");
            } else {
                commit.setCommitType("OTHER");
            }

            commit.setCommitDate(
                    Instant.ofEpochSecond(revCommit.getCommitTime())
                            .atZone(ZoneId.systemDefault())
                            .toLocalDateTime()
            );
            commit.setBranchName(
                    branchMap.getOrDefault(
                            revCommit.getName(),
                            "unknown"
                    )
            );

            // Author
            PersonIdent author = revCommit.getAuthorIdent();
            if (author != null) {
                commit.setAuthorName(author.getName());
                commit.setAuthorEmail(author.getEmailAddress());
            }

            // Committer
            PersonIdent committer = revCommit.getCommitterIdent();
            if (committer != null) {
                commit.setCommitterName(committer.getName());
                commit.setCommitterEmail(committer.getEmailAddress());
            }

            // Parent hashes
            String parentHashes =
                    List.of(revCommit.getParents())
                            .stream()
                            .map(parent -> parent.getName())
                            .collect(Collectors.joining(","));

            commit.setParentHashes(parentHashes);

            buffer.add(commit);

            if (buffer.size() >= BATCH_SIZE) {
                flushAndCollect(buffer, allSavedCommits);
            }
        }

        if (!buffer.isEmpty()) {
            flushAndCollect(buffer, allSavedCommits);
        }

        log.info("Batch commit ingestion completed. Total: {}", revCommits.size());

        return allSavedCommits; // Return all saved commits
    }

    private void flushAndCollect(List<Commit> buffer, List<Commit> allSavedCommits) {
        List<Commit> saved = commitRepository.saveAll(buffer);
        allSavedCommits.addAll(saved); // Collect saved entities
        commitRepository.flush();
        entityManager.clear();
        buffer.clear();
    }
}
