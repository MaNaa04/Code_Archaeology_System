package com.codearcheology.repository.entity;

import com.codearcheology.analysis.enums.EnrichmentStatus;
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
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "repository_seq")
    @SequenceGenerator(name = "repository_seq", sequenceName = "repository_id_seq", allocationSize = 1)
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

    @Column(name = "last_metadata_sync")
    private LocalDateTime lastMetadataSync;

    // ── Enrichment tracking (A2.3) ─────────────────────────────────────────────

    @Enumerated(EnumType.STRING)
    @Column(name = "enrichment_status", length = 50)
    private EnrichmentStatus enrichmentStatus = EnrichmentStatus.PENDING;

    @Column(name = "enrichment_started_at")
    private LocalDateTime enrichmentStartedAt;

    @Column(name = "enrichment_completed_at")
    private LocalDateTime enrichmentCompletedAt;

    @Column(name = "pr_count")
    private Integer prCount = 0;

    @Column(name = "issue_count")
    private Integer issueCount = 0;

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
