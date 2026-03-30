package com.codearcheology.analysis.entity;

import com.codearcheology.repository.entity.Repository;
import jakarta.persistence.*;
import lombok.*;
import java.time.ZonedDateTime;

@Entity
@Table(name = "issues", uniqueConstraints = {
        // GitHub issue numbers are repo-scoped, NOT globally unique.
        // Two different repos can both have issue #1. The actual uniqueness
        // constraint must be (repository_id, github_issue_number) together.
        @UniqueConstraint(name = "uq_issue_per_repo", columnNames = { "repository_id", "github_issue_number" })
})
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Issue {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "issue_seq")
    @SequenceGenerator(name = "issue_seq", sequenceName = "issue_id_seq", allocationSize = 500)
    @Column(name = "id")
    private Long id; // Auto-generated surrogate key

    /**
     * The GitHub issue number (e.g. #42). This is only unique WITHIN a repository,
     * not globally. Never use this as a JPA primary key.
     */
    @Column(name = "github_issue_number", nullable = false)
    private Long issueId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repository_id", nullable = false)
    private Repository repository;

    @Column(name = "title", columnDefinition = "TEXT")
    private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

    @Column(name = "state", length = 50)
    private String state; // OPEN, CLOSED

    @Column(name = "created_at")
    private ZonedDateTime createdAt;
}