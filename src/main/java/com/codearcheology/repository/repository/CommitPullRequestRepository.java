package com.codearcheology.repository.repository;

import com.codearcheology.repository.entity.CommitPullRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Set;

@Repository
public interface CommitPullRequestRepository extends JpaRepository<CommitPullRequest, Long> {
    List<CommitPullRequest> findByCommit_Id(Long commitId);
    List<CommitPullRequest> findByPullRequest_PrID(Long prId);
    boolean existsByCommit_IdAndPullRequest_PrID(Long commitId, Long prId);
    List<CommitPullRequest> findByCommit_RepositoryId(Long repositoryId);

    /**
     * Find all PR IDs that have at least one commit linked, for a given repository.
     * Used to identify which PRs still need API-based linking after message-based pass.
     */
    @Query("SELECT DISTINCT cpr.pullRequest.prID FROM CommitPullRequest cpr WHERE cpr.commit.repository.id = :repoId")
    Set<Long> findLinkedPrIdsByRepoId(@Param("repoId") Long repoId);
}