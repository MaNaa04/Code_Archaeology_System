package com.codearcheology.repository.controller;

import com.codearcheology.repository.dto.CommitDTO;
import com.codearcheology.repository.service.CommitService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Commits", description = "Commit History & Pagination APIs")
@RestController
@RequestMapping("/api/repositories/{repoId}/commits")
@RequiredArgsConstructor
public class CommitController {

    private final CommitService commitService;

    @Operation(
            summary = "Get paginated commits",
            description = "Returns commits for a repository with pagination, sorted by commit date descending. " +
                    "Each commit includes hash, message, author, date, type classification, and complexity score."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Commits retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = Page.class)
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Repository not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping
    public ResponseEntity<Page<CommitDTO>> getCommits(
            @Parameter(description = "Repository ID", required = true, example = "1")
            @PathVariable Long repoId,
            @Parameter(description = "Page number (0-based)", required = false, example = "0")
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "Number of commits per page", required = false, example = "50")
            @RequestParam(defaultValue = "50") int size) {

        return ResponseEntity.ok(
                commitService.getCommits(repoId, page, size)
        );
    }
}
