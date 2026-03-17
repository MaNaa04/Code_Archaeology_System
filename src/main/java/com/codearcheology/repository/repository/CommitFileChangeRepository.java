package com.codearcheology.repository.repository;

import com.codearcheology.repository.dto.HotspotDTO;
import com.codearcheology.repository.entity.CommitFileChange;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CommitFileChangeRepository
        extends JpaRepository<CommitFileChange, Long> {

    @Query("""
        SELECT new com.codearcheology.repository.dto.HotspotDTO(
            f.filePath,
            CAST(SUM(cfc.linesAdded + cfc.linesDeleted) AS long)
        )
        FROM CommitFileChange cfc
        JOIN cfc.file f
        WHERE f.repositoryId = :repositoryId
        GROUP BY f.filePath
        ORDER BY SUM(cfc.linesAdded + cfc.linesDeleted) DESC
    """)
    List<HotspotDTO> findHotspotsByRepositoryId(@Param("repositoryId") Long repositoryId);


    /**
     * Fetches a batch of file changes that haven't had their diff metrics computed yet.
     */
    @EntityGraph(attributePaths = {"commit", "commit.repository"})
    List<CommitFileChange> findByDiffComputedFalseOrderByIdAsc(Pageable pageable);

    /**
     * Optional but highly recommended: Count how many are left for logging progress.
     */
    long countByDiffComputedFalse();

}
