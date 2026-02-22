package com.codearcheology.repository.dto;

import com.codearcheology.analysis.enums.CommitType;
import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class CommitTypeSummaryDTO {
    private CommitType classification;
    private Long count;
}
