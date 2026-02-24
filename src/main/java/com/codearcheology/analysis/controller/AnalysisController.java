package com.codearcheology.analysis.controller;

import com.codearcheology.analysis.dto.GitHubIssueDto;
import com.codearcheology.analysis.dto.GitHubPullRequestDto;
import com.codearcheology.analysis.enums.CommitType;
import com.codearcheology.analysis.repository.IssueRepository;
import com.codearcheology.analysis.repository.PullRequestRepository;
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
    private final PullRequestRepository pullRequestRepository;
    private final IssueRepository issueRepository;    @GetMapping("/repo/{repoId}/prs/timeline")
    @Operation(summary = "Get PR Timeline", description = "Returns PRs from database for a repository.")
    public ResponseEntity<List<GitHubPullRequestDto>> getPrTimeline(@PathVariable Long repoId) {
        log.info("Fetching PRs from database for repo: {}", repoId);
        List<GitHubPullRequestDto> prs = pullRequestRepository.findByRepository_Id(repoId)
                .stream()
                .map(pr -> {
                    GitHubPullRequestDto dto = new GitHubPullRequestDto();
                    dto.setId((long) pr.getPrID());
                    dto.setNumber(pr.getPrID());
                    dto.setTitle(pr.getTitle());
                    dto.setBody(pr.getBody());
                    dto.setState(pr.getState());
                    dto.setCreatedAt(pr.getCreatedAt());
                    dto.setMergedAt(pr.getMergedAt());
                    return dto;
                })
                .toList();
        return ResponseEntity.ok(prs);
    }    @GetMapping("/repo/{repoId}/issues/linked")
    @Operation(summary = "Get Linked Issues", description = "Returns Issues from database for a repository.")
    public ResponseEntity<List<GitHubIssueDto>> getLinkedIssues(@PathVariable Long repoId) {
        log.info("Fetching Issues from database for repo: {}", repoId);
        List<GitHubIssueDto> issues = issueRepository.findByRepository_Id(repoId)
                .stream()
                .map(issue -> {
                    GitHubIssueDto dto = new GitHubIssueDto();
                    dto.setId(issue.getIssueId());
                    dto.setNumber(issue.getIssueId());
                    dto.setTitle(issue.getTitle());
                    dto.setBody(issue.getBody());
                    dto.setState(issue.getState());
                    dto.setCreatedAt(issue.getCreatedAt());
                    return dto;
                })
                .toList();
        return ResponseEntity.ok(issues);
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
