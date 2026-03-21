package com.codearcheology.context.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScoredPullRequest {
    private Long prId;
    private String title;
    private String body;
    private String state;
}
