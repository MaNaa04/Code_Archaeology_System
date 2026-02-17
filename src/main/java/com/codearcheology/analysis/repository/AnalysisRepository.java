package com.codearcheology.analysis.repository;

import com.codearcheology.analysis.entity.Analysis;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * JPA Repository interface for Analysis entity (Developer B domain)
 */
public interface AnalysisRepository extends JpaRepository<Analysis, Long> {

    List<Analysis> findByRepositoryId(Long repositoryId);

    List<Analysis> findByStatus(String status);
}
