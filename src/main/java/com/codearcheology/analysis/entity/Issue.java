package com.codearcheology.analysis.entity;

import com.codearcheology.repository.entity.Repository;
import jakarta.persistence.*;
import lombok.*;
import java.time.ZonedDateTime;

@Entity
@Table(name = "issues")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Issue {

    @Id
    @Column(name = "issue_id", unique = true, nullable = false)
    private Long issueId; // The actual GitHub Issue Number

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repository_id", nullable = false)
    private Repository repository;

    private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

    private String state; // OPEN, CLOSED

    @Column(name = "created_at")
    private ZonedDateTime createdAt;
}