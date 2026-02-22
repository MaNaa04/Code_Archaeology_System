package com.codearcheology.repository.dto;

import com.codearcheology.analysis.enums.CommitType;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class CommitDTO {

    private Long id;
    private String commitHash;
    private String shortHash;
    private String commitMessage;
    private String authorName;
    private String authorEmail;
    private String committerName;
    private String committerEmail;
    private LocalDateTime commitDate;
    private String parentHashes;
    private String branchName;
    private CommitType classification;
    private Integer complexityScore;
}
