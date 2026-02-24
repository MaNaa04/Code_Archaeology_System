package com.codearcheology.analysis.repository;

import com.codearcheology.analysis.entity.PullRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PullRequestRepository extends JpaRepository<PullRequest, Long> {
    // JpaRepository automatically provides the .save(), .findById(), and .findAll() methods!

    List<PullRequest> findByRepository_Id(Long repositoryId);
}