package com.codearcheology.repository.repository;

import com.codearcheology.repository.dto.HotspotDTO;
import com.codearcheology.repository.entity.CommitFileChange;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CommitFileChangeRepository
        extends JpaRepository<CommitFileChange, Long> {

    @Query("""
        SELECT new com.codearcheology.repository.dto.HotspotDTO(
            f.filePath,
            COUNT(cfc.id)
        )
        FROM CommitFileChange cfc
        JOIN cfc.file f
        WHERE f.repositoryId = :repositoryId
        GROUP BY f.filePath
        ORDER BY COUNT(cfc.id) DESC
    """)
    List<HotspotDTO> findHotspotsByRepositoryId(@Param("repositoryId") Long repositoryId);
}
