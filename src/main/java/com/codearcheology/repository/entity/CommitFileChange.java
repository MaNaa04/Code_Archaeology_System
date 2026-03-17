package com.codearcheology.repository.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "commit_file_changes")
@Getter
@Setter
public class CommitFileChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "commit_id")
    private Commit commit;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "file_id")
    private FileEntity file;

    @Column(name = "change_type")
    private String changeType;

    @Column(name = "old_path")
    private String oldPath;

    @Column(name = "new_path")
    private String newPath;

    @Column(name = "lines_added")
    private Integer linesAdded;

    @Column(name = "lines_deleted")
    private Integer linesDeleted;

    @Column(name = "diff_content", columnDefinition = "TEXT")
    private String diffContent; // will remain NULL - lazy diff strategy

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "diff_computed", nullable = false)
    private Boolean diffComputed = false;
}
