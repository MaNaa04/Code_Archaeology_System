package com.codearcheology.analysis.controller;

import com.codearcheology.analysis.dto.GitHubIssueDto;
import com.codearcheology.analysis.dto.GitHubPullRequestDto;
import com.codearcheology.analysis.enums.CommitType;
import com.codearcheology.analysis.service.CommitClassificationService;
import com.codearcheology.analysis.service.GitHubApiClient;
import com.codearcheology.repository.dto.CommitDTO;
import com.codearcheology.repository.dto.CommitTypeSummaryDTO;
import com.codearcheology.repository.dto.HotspotDTO;
import com.codearcheology.repository.service.CommitService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/analysis")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Analysis & Intelligence API", description = "Endpoints for enriched repository data, commit classifications, and AI insights")
public class AnalysisController {

    private final GitHubApiClient gitHubApiClient;
    private final CommitClassificationService classificationService;
    private final CommitService commitService;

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

    @GetMapping("/repo/{repoId}/commits/classified")
    @Operation(summary = "Get Classified Commits", description = "Returns commit classification distribution for a repository.")
    public ResponseEntity<List<CommitTypeSummaryDTO>> getClassifiedCommits(
            @PathVariable Long repoId) {

        log.info("Fetching classification summary for repo: {}", repoId);
        return ResponseEntity.ok(commitService.getCommitTypeSummary(repoId));
    }

    @GetMapping("/commits/{commitHash}/context")
    @Operation(summary = "Get Commit Context", description = "Returns commit details including classification, author, and metadata.")
    public ResponseEntity<CommitDTO> getCommitContext(@PathVariable String commitHash) {

        log.info("Fetching commit context for: {}", commitHash);
        return ResponseEntity.ok(commitService.getCommitByHash(commitHash));
    }

    @GetMapping("/repo/{repoId}/hotspots")
    @Operation(summary = "Get Code Hotspots", description = "Returns most frequently changed files, useful for identifying technical debt.")
    public ResponseEntity<List<HotspotDTO>> getHotspots(@PathVariable Long repoId) {

        log.info("Fetching hotspots for repo: {}", repoId);
        return ResponseEntity.ok(commitService.getHotspots(repoId));
    }
}
