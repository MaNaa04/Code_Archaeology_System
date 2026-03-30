package com.codearcheology.repository.repository;

import com.codearcheology.repository.entity.FunctionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FunctionEntityRepository extends JpaRepository<FunctionEntity, Long> {

    Optional<FunctionEntity> findByFileIdAndSignature(Long fileId, String signature);

    List<FunctionEntity> findByRepositoryId(Long repositoryId);

    List<FunctionEntity> findByRepositoryIdAndFilePath(Long repositoryId, String filePath);

    @org.springframework.transaction.annotation.Transactional
    @Modifying(clearAutomatically = true)
    @Query("DELETE FROM FunctionEntity f WHERE f.repository.id = :repoId")
    void deleteByRepositoryId(@Param("repoId") Long repoId);
}
