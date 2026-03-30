package com.codearcheology.repository.entity;

import com.codearcheology.analysis.enums.CommitType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "commits",
        uniqueConstraints = @UniqueConstraint(columnNames = {"repository_id", "commit_hash"}))
@Getter
@Setter
public class Commit {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "commit_seq")
    @SequenceGenerator(name = "commit_seq", sequenceName = "commit_id_seq", allocationSize = 500)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repository_id", nullable = false)
    private Repository repository;

    @Column(name = "commit_hash", nullable = false)
    private String commitHash;

    @Column(name = "short_hash")
    private String shortHash;

    @Column(name = "author_name")
    private String authorName;

    @Column(name = "author_email")
    private String authorEmail;

    @Column(name = "committer_name")
    private String committerName;

    @Column(name = "committer_email")
    private String committerEmail;

    @Column(name = "commit_message")
    private String commitMessage;

    @Column(name = "commit_date", nullable = false)
    private LocalDateTime commitDate;

    @Column(name = "parent_hashes")
    private String parentHashes;

    @Column(name = "branch_name")
    private String branchName;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false)
    private CommitType classification;

    @Column(name = "complexity_score")
    private Integer complexityScore;

    @Column(name = "lines_added")
    private Integer linesAdded = 0;

    @Column(name = "lines_deleted")
    private Integer linesDeleted = 0;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
