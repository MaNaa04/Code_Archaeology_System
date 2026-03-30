package com.codearcheology.repository.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "function_entities")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class FunctionEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "function_entity_seq")
    @SequenceGenerator(name = "function_entity_seq", sequenceName = "function_entity_id_seq", allocationSize = 500)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repository_id", nullable = false)
    private Repository repository;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "file_id")
    private FileEntity file;

    @Column(name = "file_path", length = 1000)
    private String filePath;

    private String name;
    private String signature;
    private String language;

    @Column(name = "start_line")
    private Integer startLine;

    @Column(name = "end_line")
    private Integer endLine;

    @Column(name = "commit_hash", length = 40)
    private String commitHash;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
