package com.codearcheology.repository.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class CommitTypeSummaryDTO {
    private String commitType;
    private Long count;
}
