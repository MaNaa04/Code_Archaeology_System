package com.codearcheology.repository.repository;

import com.codearcheology.repository.dto.CommitTimelineDTO;
import com.codearcheology.repository.dto.CommitTypeSummaryDTO;
import com.codearcheology.repository.dto.ContributorDTO;
import com.codearcheology.repository.entity.Commit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CommitRepository extends JpaRepository<Commit, Long> {

    long countByRepositoryId(Long repositoryId);

    Optional<Commit> findByCommitHashAndRepositoryId(
            String commitHash,
            Long repositoryId
    );

    @Query("SELECT c FROM Commit c JOIN FETCH c.repository WHERE c.commitHash = :commitHash")
    Optional<Commit> findByCommitHashWithRepository(@Param("commitHash") String commitHash);

    Optional<Commit> findByCommitHash(String commitHash);

    List<Commit> findByRepositoryId(Long repositoryId);

    Page<Commit> findByRepositoryId(Long repositoryId, Pageable pageable);

    Optional<Commit> findTopByRepositoryIdOrderByCommitDateDesc(Long repositoryId);

    Optional<Commit> findByRepository_IdAndShortHash(Long repositoryId, String shortHash);

    @Query("""
        SELECT new com.codearcheology.repository.dto.CommitTimelineDTO(
            FUNCTION('TO_CHAR', c.commitDate, 'YYYY-MM'),
            COUNT(c.id)
        )
        FROM Commit c
        WHERE c.repository.id = :repositoryId
        GROUP BY FUNCTION('TO_CHAR', c.commitDate, 'YYYY-MM')
        ORDER BY FUNCTION('TO_CHAR', c.commitDate, 'YYYY-MM')
    """)
    List<CommitTimelineDTO> getCommitTimeline(@Param("repositoryId") Long repositoryId);

    @Query("""
        SELECT new com.codearcheology.repository.dto.ContributorDTO(
            c.authorName,
            COUNT(c.id)
        )
        FROM Commit c
        WHERE c.repository.id = :repositoryId
        GROUP BY c.authorName
        ORDER BY COUNT(c.id) DESC
    """)
    List<ContributorDTO> findTopContributors(@Param("repositoryId") Long repositoryId);

    @Query("""
        SELECT new com.codearcheology.repository.dto.CommitTypeSummaryDTO(
            c.classification,
            COUNT(c.id)
        )
        FROM Commit c
        WHERE c.repository.id = :repositoryId
        GROUP BY c.classification
        ORDER BY COUNT(c.id) DESC
    """)
    List<CommitTypeSummaryDTO> getCommitTypeSummary(@Param("repositoryId") Long repositoryId);

    @Query("SELECT AVG(c.complexityScore) FROM Commit c WHERE c.repository.id = :id AND c.complexityScore IS NOT NULL")
    Double findAvgComplexityByRepositoryId(@Param("id") Long id);

    @Query("SELECT COUNT(DISTINCT c.authorEmail) FROM Commit c WHERE c.repository.id = :id")
    Long countDistinctContributorsByRepositoryId(@Param("id") Long id);

}
