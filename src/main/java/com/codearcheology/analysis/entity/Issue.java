package com.codearcheology.analysis.entity;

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

    @Column(name = "repository_id", nullable = false)
    private Long repositoryId;

    private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

    private String state; // OPEN, CLOSED

    @Column(name = "created_at")
    private ZonedDateTime createdAt;
}