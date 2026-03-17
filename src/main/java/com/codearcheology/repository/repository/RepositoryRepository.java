package com.codearcheology.repository.repository;

import com.codearcheology.repository.entity.Repository;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RepositoryRepository extends JpaRepository<Repository, Long> {


    
    Optional<Repository> findByUrl(String url);
}
