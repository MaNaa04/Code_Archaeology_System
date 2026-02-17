package com.codearcheology.analysis.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * DTO for Analysis entity (Developer B domain)
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnalysisDTO {

    private Long id;
    private Long repositoryId;
    private String type;
    private String result;
    private String status;
    private LocalDateTime startedAt;
    private LocalDateTime completedAt;
    private LocalDateTime createdAt;
}
