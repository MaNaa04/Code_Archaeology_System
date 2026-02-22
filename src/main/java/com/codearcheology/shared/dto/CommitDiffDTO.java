package com.codearcheology.shared.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class CommitDiffDTO {

    private String commitHash;
    private String parentHash;

    private List<FileDiff> files;

    @Data
    @Builder
    public static class FileDiff {
        private String oldPath;
        private String newPath;
        private String changeType;
        private String diffContent;
        private int linesAdded;
        private int linesDeleted;
    }
}
