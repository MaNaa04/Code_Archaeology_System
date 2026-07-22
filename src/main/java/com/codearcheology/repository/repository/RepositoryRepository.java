package com.codearcheology.repository.repository;

import com.codearcheology.analysis.enums.EnrichmentStatus;
import com.codearcheology.repository.entity.Repository;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface RepositoryRepository extends JpaRepository<Repository, Long> {

    Optional<Repository> findByUrl(String url);

    @Modifying
    @Query("UPDATE Repository r SET r.enrichmentStatus = :status, r.updatedAt = CURRENT_TIMESTAMP WHERE r.id = :id")
    void updateEnrichmentStatus(@Param("id") Long id, @Param("status") EnrichmentStatus status);

    @Modifying
    @Query("UPDATE Repository r SET r.enrichmentStatus = :status, r.enrichmentStartedAt = :startedAt, r.enrichmentCompletedAt = null, r.updatedAt = CURRENT_TIMESTAMP WHERE r.id = :id")
    void updateEnrichmentStatusWithStart(@Param("id") Long id, @Param("status") EnrichmentStatus status, @Param("startedAt") LocalDateTime startedAt);

    @Modifying
    @Query("UPDATE Repository r SET r.enrichmentStatus = :status, r.enrichmentCompletedAt = :completedAt, r.updatedAt = CURRENT_TIMESTAMP WHERE r.id = :id")
    void updateEnrichmentStatusWithCompletion(@Param("id") Long id, @Param("status") EnrichmentStatus status, @Param("completedAt") LocalDateTime completedAt);

    @Modifying
    @Query("UPDATE Repository r SET r.prCount = :prCount, r.issueCount = :issueCount, r.updatedAt = CURRENT_TIMESTAMP WHERE r.id = :id")
    void updateCounts(@Param("id") Long id, @Param("prCount") int prCount, @Param("issueCount") int issueCount);
}
