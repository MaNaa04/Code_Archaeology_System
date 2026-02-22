package com.codearcheology.repository.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "repositories")
@Getter
@Setter
public class Repository {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 500)
    private String url;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(name = "clone_path", length = 500)
    private String clonePath;

    @Column(nullable = false, length = 50)
    private String status;

    @Column(name = "total_commits")
    private Integer totalCommits;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "last_analyzed_at")
    private LocalDateTime lastAnalyzedAt;


    @Column(name = "last_accessed_at")
    private LocalDateTime lastAccessedAt;


    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

}
