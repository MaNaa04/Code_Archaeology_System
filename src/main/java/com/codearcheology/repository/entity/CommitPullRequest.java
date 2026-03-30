package com.codearcheology.repository.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Table(name = "commit_pull_requests")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CommitPullRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "commit_pr_seq")
    @SequenceGenerator(name = "commit_pr_seq", sequenceName = "commit_pr_id_seq", allocationSize = 500)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "commit_id", nullable = false)
    private Commit commit;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pr_id", nullable = false)
    private com.codearcheology.analysis.entity.PullRequest pullRequest;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}