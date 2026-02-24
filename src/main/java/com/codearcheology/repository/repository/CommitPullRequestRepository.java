package com.codearcheology.repository.repository;

import com.codearcheology.repository.entity.CommitPullRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface CommitPullRequestRepository extends JpaRepository<CommitPullRequest, Long> {
    List<CommitPullRequest> findByCommit_Id(Long commitId);
    List<CommitPullRequest> findByPullRequest_PrID(Long prId);
    boolean existsByCommit_IdAndPullRequest_PrID(Long commitId, Long prId);
}