package com.codearcheology.analysis.repository;

import com.codearcheology.analysis.entity.PullRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PullRequestRepository extends JpaRepository<PullRequest, Long> {
    // JpaRepository automatically provides the .save(), .findById(), and .findAll()
    // methods!

    List<PullRequest> findByRepository_Id(Long repositoryId);

    /**
     * Look up a PR by its GitHub PR number scoped to a specific repository.
     * Used by the delta refresh upsert to avoid duplicate key violations.
     */
    Optional<PullRequest> findByPrIDAndRepository_Id(long prId, Long repositoryId);

    /** Total PRs stored for a repository — used for enrichment status tracking. */
    long countByRepository_Id(Long repositoryId);
}