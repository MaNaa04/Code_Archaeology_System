package com.codearcheology.repository.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class CommitTimelineDTO {
    private String period;
    private Long commitCount;
}
