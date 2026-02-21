package com.codearcheology.analysis.repository;

import com.codearcheology.analysis.entity.PullRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PullRequestRepository extends JpaRepository<PullRequest, Long> {
    // JpaRepository automatically provides the .save(), .findById(), and .findAll() methods!
}