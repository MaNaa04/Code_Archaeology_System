package com.codearcheology.analysis.repository;

import com.codearcheology.analysis.entity.Issue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface IssueRepository extends JpaRepository<Issue, Long> {

    List<Issue> findByRepository_Id(Long repositoryId);
}
