package com.codearcheology.context.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScoredCommit {
    private Long commitId;
    private String commitHash;
    private String commitMessage;
    private String authorName;
    private LocalDateTime commitDate;
    private int linesAdded;
    private int linesDeleted;

    private double lexicalScore;
    private double impactScore;
    private double traceabilityBoost;
    private double recencyMultiplier;
    private double totalScore;

    private boolean hasLinkedPR;
    private boolean hasLinkedIssue;
}
