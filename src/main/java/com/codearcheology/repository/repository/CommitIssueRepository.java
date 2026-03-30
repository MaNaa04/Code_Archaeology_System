package com.codearcheology.repository.repository;

import com.codearcheology.repository.entity.CommitIssue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface CommitIssueRepository extends JpaRepository<CommitIssue, Long> {
    List<CommitIssue> findByCommit_Id(Long commitId);
    List<CommitIssue> findByIssue_Id(Long issueId);
    boolean existsByCommit_IdAndIssue_Id(Long commitId, Long issueId);
    List<CommitIssue> findByCommit_RepositoryId(Long repositoryId);
}