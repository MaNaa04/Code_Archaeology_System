package com.codearcheology.context.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextResult {
    private List<ScoredCommit> commits;
    private List<ScoredPullRequest> pullRequests;
    private int totalCandidatesScanned;
    private List<CommitContext> enrichedCommits;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CommitContext {
        private ScoredCommit commit;
        private List<FileDiff> diffs;
        private List<FunctionSnippet> functions;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FileDiff {
        private String oldPath;
        private String newPath;
        private String changeType;
        private String diffContent;
        private int linesAdded;
        private int linesDeleted;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FunctionSnippet {
        private String filePath;
        private String functionName;
        private String sourceCode;
    }
}
