package com.codearcheology.repository.controller;

import com.codearcheology.repository.dto.CommitTimelineDTO;
import com.codearcheology.repository.dto.CommitTypeSummaryDTO;
import com.codearcheology.repository.dto.ContributorDTO;
import com.codearcheology.repository.dto.HotspotDTO;
import com.codearcheology.repository.service.CommitService;
import com.codearcheology.repository.service.RepositoryService;
import com.codearcheology.shared.dto.RepositoryDTO;
import com.codearcheology.shared.dto.RepositoryHealthDTO;
import com.codearcheology.shared.dto.RepositoryStatusDTO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "Repositories", description = "Repository Management & Analytics APIs")
@RestController
@RequestMapping("/api/repositories")
@RequiredArgsConstructor
public class RepositoryController {

    private final RepositoryService repositoryService;
    private final CommitService commitService;

    @Operation(
            summary = "Start repository analysis",
            description = "Starts asynchronous ingestion and analysis of a Git repository. " +
                    "Returns immediately with status PROCESSING. Use /status endpoint to track progress.",
            requestBody = @RequestBody(
                    description = "Repository URL to analyze",
                    required = true,
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = Map.class),
                            examples = @ExampleObject(
                                    name = "GitHub Repository",
                                    value = "{ \"url\": \"https://github.com/username/repository.git\" }"
                            )
                    )
            )
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Analysis started successfully",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(
                                    value = "{ \"status\": \"PROCESSING\", \"message\": \"Repository analysis started\" }"
                            )
                    )
            ),
            @ApiResponse(responseCode = "400", description = "Invalid repository URL"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @PostMapping("/analyze")
    public ResponseEntity<?> analyzeRepository(@org.springframework.web.bind.annotation.RequestBody Map<String, String> request) {
        // ...existing code...
        String repoUrl = request.get("url");

        if (repoUrl == null || repoUrl.isBlank()) {
            return ResponseEntity.badRequest()
                    .body("Repository URL is required");
        }

        repositoryService.analyzeRepository(repoUrl);

        return ResponseEntity.ok(
                Map.of(
                        "status", "PROCESSING",
                        "message", "Repository analysis started"
                )
        );
    }

    @Operation(
            summary = "List all repositories",
            description = "Returns all repositories with their metadata including status, commit count, and timestamps"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "List of repositories retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = RepositoryDTO.class)
                    )
            ),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping
    public ResponseEntity<List<RepositoryDTO>> getAllRepositories() {
        // ...existing code...
        return ResponseEntity.ok(
                repositoryService.getAllRepositories()
        );
    }

    @Operation(
            summary = "Get repository by ID",
            description = "Returns detailed information about a specific repository including name, URL, status, and commit count"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Repository found",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = RepositoryDTO.class)
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{id}")
    public ResponseEntity<RepositoryDTO> getRepositoryById(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        return ResponseEntity.ok(repositoryService.getRepositoryById(id));
    }

    @Operation(
            summary = "Delete repository (database only)",
            description = "Deletes repository metadata from database. Note: Disk clone remains. Use /cleanup for full deletion."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Repository deleted successfully",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(
                                    value = "{ \"status\": \"DELETED\", \"message\": \"Repository deleted successfully\" }"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @DeleteMapping("/{id}")
    public ResponseEntity<?> deleteRepository(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        repositoryService.deleteRepository(id);

        return ResponseEntity.ok(
                Map.of(
                        "status", "DELETED",
                        "message", "Repository deleted successfully"
                )
        );
    }

    @Operation(
            summary = "Get repository status",
            description = "Returns current processing status (PROCESSING, COMPLETED, FAILED, UPDATING)"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Status retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = RepositoryStatusDTO.class)
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{id}/status")
    public ResponseEntity<RepositoryStatusDTO> getRepositoryStatus(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id
    ) {
        // ...existing code...
        return ResponseEntity.ok(
                repositoryService.getRepositoryStatus(id)
        );
    }

    @Operation(
            summary = "Refresh repository",
            description = "Updates repository with new commits incrementally. Only fetches commits added since last analysis."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Refresh started successfully",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(
                                    value = "{ \"status\": \"UPDATING\", \"message\": \"Repository refresh started\" }"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @PostMapping("/{id}/refresh")
    public ResponseEntity<?> refreshRepository(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        repositoryService.refreshRepository(id);

        return ResponseEntity.ok(
                Map.of(
                        "status", "UPDATING",
                        "message", "Repository refresh started"
                )
        );
    }

    @Operation(
            summary = "Get file hotspots",
            description = "Returns most frequently changed files, ordered by change count descending. " +
                    "Useful for identifying technical debt and risky files."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Hotspots retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = HotspotDTO.class)
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{id}/hotspots")
    public ResponseEntity<List<HotspotDTO>> getHotspots(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        return ResponseEntity.ok(commitService.getHotspots(id));
    }

    @Operation(
            summary = "Get commit timeline",
            description = "Returns commit activity aggregated by month (YYYY-MM format). " +
                    "Useful for visualizing development velocity and activity patterns."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Timeline retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CommitTimelineDTO.class),
                            examples = @ExampleObject(
                                    value = "[{ \"period\": \"2024-01\", \"commitCount\": 124 }]"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{id}/timeline")
    public ResponseEntity<List<CommitTimelineDTO>> getTimeline(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        return ResponseEntity.ok(commitService.getTimeline(id));
    }

    @Operation(
            summary = "Get top contributors",
            description = "Returns developers ranked by commit count, ordered descending. " +
                    "Useful for identifying code ownership and bus factor."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Contributors retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ContributorDTO.class),
                            examples = @ExampleObject(
                                    value = "[{ \"authorName\": \"John Doe\", \"commitCount\": 532 }]"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{id}/contributors")
    public ResponseEntity<List<ContributorDTO>> getContributors(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        return ResponseEntity.ok(commitService.getContributors(id));
    }

    @Operation(
            summary = "Get commit classification summary",
            description = "Returns distribution of commit types (BUG_FIX, FEATURE, REFACTOR, TEST, OTHER). " +
                    "Useful for understanding development patterns and quality metrics."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Classification summary retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CommitTypeSummaryDTO.class),
                            examples = @ExampleObject(
                                    value = "[{ \"commitType\": \"BUG_FIX\", \"count\": 345 }]"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{id}/classification-summary")
    public ResponseEntity<List<CommitTypeSummaryDTO>> getClassificationSummary(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        return ResponseEntity.ok(commitService.getCommitTypeSummary(id));
    }

    @Operation(
            summary = "Full cleanup (database + disk)",
            description = "Permanently deletes repository from database AND removes disk clone. This action cannot be undone."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Repository and disk clone deleted successfully",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(
                                    value = "{ \"status\": \"DELETED\", \"message\": \"Repository and disk clone deleted successfully\" }"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @DeleteMapping("/{id}/cleanup")
    public ResponseEntity<?> cleanupRepository(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        repositoryService.cleanupRepository(id);
        return ResponseEntity.ok(
                Map.of(
                        "status", "DELETED",
                        "message", "Repository and disk clone deleted successfully"
                )
        );
    }

    @Operation(
            summary = "Get repository health metrics",
            description = "Returns comprehensive health information including total commits, files, contributors, " +
                    "disk usage, average complexity, and last access timestamps. Useful for monitoring and maintenance."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Health metrics retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = RepositoryHealthDTO.class)
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{id}/health")
    public ResponseEntity<RepositoryHealthDTO> getRepositoryHealth(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long id) {
        // ...existing code...
        return ResponseEntity.ok(repositoryService.getRepositoryHealth(id));
    }

}
