package com.codearcheology.analysis.service;

import com.codearcheology.analysis.enums.EnrichmentStatus;
import com.codearcheology.repository.repository.RepositoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * Dedicated transactional boundary for all enrichment-related DB writes.
 *
 * WHY THIS EXISTS:
 * Spring AOP proxies only intercept public method calls on separate beans.
 * @Transactional on private methods in the same class is silently ignored,
 * causing @Modifying JPQL updates to fail with "Executing an update/delete query"
 * unless wrapped in an active transaction from a public bean method.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class EnrichmentPersistenceService {

    private final RepositoryRepository repositoryRepository;

    @Transactional
    public void setEnrichmentStatus(Long repoId, EnrichmentStatus status) {
        try {
            if (status == EnrichmentStatus.FETCHING_PRS) {
                repositoryRepository.updateEnrichmentStatusWithStart(repoId, status, LocalDateTime.now());
            } else if (status == EnrichmentStatus.COMPLETED
                    || status == EnrichmentStatus.PARTIAL
                    || status == EnrichmentStatus.FAILED) {
                repositoryRepository.updateEnrichmentStatusWithCompletion(repoId, status, LocalDateTime.now());
            } else {
                repositoryRepository.updateEnrichmentStatus(repoId, status);
            }
            log.info("[EnrichmentStatus] repo={} → {}", repoId, status);
        } catch (Exception e) {
            log.error("[EnrichmentStatus] Failed to persist status {} for repo {}: {}", status, repoId, e.getMessage());
        }
    }

    @Transactional
    public void updateCounts(Long repoId, int prCount, int issueCount) {
        try {
            repositoryRepository.updateCounts(repoId, prCount, issueCount);
            log.info("[EnrichmentCounts] repo={} — pr_count={}, issue_count={} persisted to DB", repoId, prCount, issueCount);
        } catch (Exception e) {
            log.error("[EnrichmentCounts] Failed to update counts for repo {}: {}", repoId, e.getMessage());
        }
    }
}
