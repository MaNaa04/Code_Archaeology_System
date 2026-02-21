package com.codearcheology.analysis.controller;

import com.codearcheology.analysis.dto.GitHubIssueDto;
import com.codearcheology.analysis.dto.GitHubPullRequestDto;
import com.codearcheology.analysis.entity.CommitType;
import com.codearcheology.analysis.service.CommitClassificationService;
import com.codearcheology.analysis.service.GitHubApiClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/analysis")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Analysis & Intelligence API", description = "Endpoints for enriched repository data, commit classifications, and AI insights")
public class AnalysisController {

    private final GitHubApiClient gitHubApiClient;
    private final CommitClassificationService classificationService;

    @GetMapping("/repo/{repoId}/prs/timeline")
    @Operation(summary = "Get PR Timeline", description = "Returns live PRs from GitHub to verify the WebClient pipeline.")
    public Flux<GitHubPullRequestDto> getPrTimeline(
            @PathVariable Long repoId,
            @RequestParam String owner,
            @RequestParam String repoName) {

        log.info("Fetching live PRs via WebClient for {}/{}", owner, repoName);
        return gitHubApiClient.fetchPullRequestsForRepo(owner, repoName);
    }

    @GetMapping("/repo/{repoId}/issues/linked")
    @Operation(summary = "Get Linked Issues", description = "Returns live Issues from GitHub to verify data mapping and filtering.")
    public Flux<GitHubIssueDto> getLinkedIssues(
            @PathVariable Long repoId,
            @RequestParam String owner,
            @RequestParam String repoName) {

        log.info("Fetching live Issues via WebClient for {}/{}", owner, repoName);
        return gitHubApiClient.fetchIssuesForRepo(owner, repoName);
    }

    @GetMapping("/commits/classify/test")
    @Operation(summary = "Test Commit Classification", description = "Pass a raw commit message to see how the heuristic engine categorizes it in real-time.")
    public Map<String, Object> testClassification(@RequestParam String commitMessage) {

        CommitType type = classificationService.classifyCommit(commitMessage);
        return Map.of(
                "message", commitMessage,
                "classification", type
        );
    }

    // --- PENDING DEVELOPER A INTEGRATION ENDPOINTS ---

    @GetMapping("/repo/{repoId}/commits/classified")
    @Operation(summary = "Get Classified Commits", description = "Pending Developer A DB sync: Waiting for core Commits table.")
    public String getClassifiedCommits(@PathVariable Long repoId, @RequestParam(required = false) CommitType type) {
        return "Pending: Waiting for Developer A's Commit entity to map the database foreign keys.";
    }

    @GetMapping("/commits/{commitHash}/context")
    @Operation(summary = "Get Commit Context", description = "Pending Developer A DB sync: Waiting for core Commits table.")
    public String getCommitContext(@PathVariable String commitHash) {
        return "Pending: Waiting for Developer A's Commit entity.";
    }

    @GetMapping("/repo/{repoId}/hotspots")
    @Operation(summary = "Get Code Hotspots", description = "Placeholder for Phase 3.")
    public String getHotspots(@PathVariable Long repoId) {
        return "Phase 3 feature.";
    }
}