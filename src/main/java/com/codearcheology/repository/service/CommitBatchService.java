package com.codearcheology.repository.service;

import com.codearcheology.analysis.enums.CommitType;
import com.codearcheology.analysis.service.CommitClassificationService;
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
    private final CommitClassificationService commitClassificationService;

    private static final int BATCH_SIZE = 500;

    public List<Commit> saveCommitsInBatches(
            Long repositoryId,
            List<RevCommit> revCommits,
            Map<String, String> branchMap
    ) {
        // Phase 1: classify all — no DB connection held
        Map<String, CommitType> classifications = revCommits.parallelStream()
                .collect(Collectors.toMap(
                        RevCommit::getName,
                        rc -> commitClassificationService.classifyCommit(rc.getFullMessage()),
                        (existing, replacement) -> existing
                ));

        // Phase 2: persist — transaction held only during actual DB writes
        return saveCommitsTransactional(repositoryId, revCommits, branchMap, classifications);
    }

    @Transactional
    protected List<Commit> saveCommitsTransactional(
            Long repositoryId,
            List<RevCommit> revCommits,
            Map<String, String> branchMap,
            Map<String, CommitType> classifications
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

            // 🔥 Enum-based Commit Classification
            commit.setClassification(
                    classifications.get(revCommit.getName())
            );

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
