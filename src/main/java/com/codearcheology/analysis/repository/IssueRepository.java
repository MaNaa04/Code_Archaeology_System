package com.codearcheology.analysis.repository;

import com.codearcheology.analysis.entity.Issue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface IssueRepository extends JpaRepository<Issue, Long> {

    List<Issue> findByRepository_Id(Long repositoryId);

    /**
     * Look up an issue by its GitHub issue number scoped to a specific repository.
     * Use this instead of findById() — GitHub issue numbers are not globally
     * unique.
     */
    Optional<Issue> findByRepository_IdAndIssueId(Long repositoryId, Long githubIssueNumber);

    /**
     * Total Issues stored for a repository — used for enrichment status tracking.
     */
    long countByRepository_Id(Long repositoryId);
}
