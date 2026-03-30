package com.codearcheology.repository.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "files",
        uniqueConstraints = @UniqueConstraint(columnNames = {"repository_id", "file_path"}))
@Getter
@Setter
public class FileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "file_entity_seq")
    @SequenceGenerator(name = "file_entity_seq", sequenceName = "file_entity_id_seq", allocationSize = 500)
    private Long id;

    @Column(name = "repository_id", nullable = false)
    private Long repositoryId;

    @Column(name = "file_path", nullable = false, length = 1000)
    private String filePath;

    @Column(nullable = false)
    private String status = "active";

    @Column(name = "first_commit_id")
    private Long firstCommitId;

    @Column(name = "last_commit_id")
    private Long lastCommitId;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
