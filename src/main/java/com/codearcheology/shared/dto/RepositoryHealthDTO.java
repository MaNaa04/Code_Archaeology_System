package com.codearcheology.shared.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RepositoryHealthDTO {
    private Long totalCommits;
    private Long totalFiles;
    private Long totalFileChanges;
    private String storageSizeOnDisk;
    private LocalDateTime lastAnalyzed;
    private LocalDateTime lastAccessed;
    private String ingestionMode;
    private String status;
    private Integer contributorCount;
    private Double avgComplexityScore;
}
