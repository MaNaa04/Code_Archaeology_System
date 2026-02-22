package com.codearcheology.repository.repository;

import com.codearcheology.repository.entity.FileEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FileRepository extends JpaRepository<FileEntity, Long> {

    Optional<FileEntity> findByRepositoryIdAndFilePath(Long repositoryId,
                                                       String filePath);

    List<FileEntity> findByRepositoryId(Long repositoryId);

    long countByRepositoryId(Long repositoryId);
}
