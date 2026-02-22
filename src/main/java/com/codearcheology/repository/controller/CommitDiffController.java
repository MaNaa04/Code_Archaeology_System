package com.codearcheology.repository.controller;

import com.codearcheology.repository.dto.CommitDTO;
import com.codearcheology.repository.service.CommitService;
import com.codearcheology.repository.service.OnDemandDiffService;
import com.codearcheology.shared.dto.CommitDiffDTO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Commits", description = "Commit & Diff APIs")
@RestController
@RequestMapping("/api/commits")
@RequiredArgsConstructor
@Slf4j
public class CommitDiffController {

    private final OnDemandDiffService onDemandDiffService;
    private final CommitService commitService;

    @Operation(
            summary = "Get commit details",
            description = "Returns commit metadata including hash, message, author, date, type classification, " +
                    "complexity score, and parent hashes. Does not include diff content (use /diff endpoint for that)."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Commit details retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CommitDTO.class)
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Commit not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{hash}")
    public ResponseEntity<CommitDTO> getCommit(
            @Parameter(description = "Full commit hash (SHA-1)", required = true, example = "a1b2c3d4e5f6g7h8i9j0")
            @PathVariable String hash) {
        log.info("Received request for commit details: {}", hash);
        return ResponseEntity.ok(commitService.getCommitByHash(hash));
    }

    @Operation(
            summary = "Get files changed in commit",
            description = "Returns list of files modified in the commit with change types (ADD, MODIFY, DELETE, RENAME) " +
                    "but without diff content. Fast operation for getting file list only."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Files list retrieved successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CommitDiffDTO.class),
                            examples = @ExampleObject(
                                    value = "{ \"commitHash\": \"a1b2c3d4\", \"parentHash\": \"e5f6g7h8\", " +
                                            "\"files\": [{ \"oldPath\": \"src/Main.java\", \"newPath\": \"src/Main.java\", " +
                                            "\"changeType\": \"MODIFY\", \"diffContent\": null }] }"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Commit not found"),
            @ApiResponse(responseCode = "500", description = "Internal server error")
    })
    @GetMapping("/{hash}/files")
    public ResponseEntity<CommitDiffDTO> getCommitFiles(
            @Parameter(description = "Full commit hash (SHA-1)", required = true, example = "a1b2c3d4e5f6g7h8i9j0")
            @PathVariable String hash) {
        log.info("Received request for commit files: {}", hash);

        try {
            CommitDiffDTO diff = onDemandDiffService.generateDiff(hash);
            // Return without full diff content for performance
            diff.getFiles().forEach(file -> file.setDiffContent(null));
            return ResponseEntity.ok(diff);
        } catch (RuntimeException e) {
            log.error("Failed to get files for commit: {}", hash, e);
            return ResponseEntity.notFound().build();
        }
    }

    @Operation(
            summary = "Generate commit diff on-demand",
            description = "Lazily generates full diff with file content changes from persistent clone repository. " +
                    "Returns unified diff format for each changed file. This operation does NOT store diff in database. " +
                    "Note: May take 100-500ms depending on repository size and number of files changed."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Diff generated successfully",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CommitDiffDTO.class),
                            examples = @ExampleObject(
                                    value = "{ \"commitHash\": \"a1b2c3d4\", \"parentHash\": \"e5f6g7h8\", " +
                                            "\"files\": [{ \"oldPath\": \"src/Main.java\", \"newPath\": \"src/Main.java\", " +
                                            "\"changeType\": \"MODIFY\", \"diffContent\": \"@@ -10,7 +10,7 @@\\n public class Main {\" }] }"
                            )
                    )
            ),
            @ApiResponse(responseCode = "404", description = "Commit not found or repository clone missing"),
            @ApiResponse(responseCode = "500", description = "Internal server error or diff generation failed")
    })
    @GetMapping("/{commitHash}/diff")
    public ResponseEntity<CommitDiffDTO> getCommitDiff(
            @Parameter(description = "Full commit hash (SHA-1)", required = true, example = "a1b2c3d4e5f6g7h8i9j0")
            @PathVariable String commitHash
    ) {
        log.info("Received request for diff: {}", commitHash);

        try {
            CommitDiffDTO diff = onDemandDiffService.generateDiff(commitHash);
            return ResponseEntity.ok(diff);
        } catch (RuntimeException e) {
            log.error("Failed to generate diff for commit: {}", commitHash, e);
            return ResponseEntity.notFound().build();
        }
    }

    /**
     * Get diff summary (just file paths and change types, no content)
     * This is much faster and useful for overview
     *
     * Example: GET /api/commits/a1b2c3d4/diff/summary
     */
    @GetMapping("/{commitHash}/diff/summary")
    public ResponseEntity<CommitDiffDTO> getCommitDiffSummary(
            @PathVariable String commitHash
    ) {
        log.info("Received request for diff summary: {}", commitHash);

        try {
            CommitDiffDTO diff = onDemandDiffService.generateDiff(commitHash);

            // Remove diff content to make response lighter
            diff.getFiles().forEach(file -> file.setDiffContent(null));

            return ResponseEntity.ok(diff);
        } catch (RuntimeException e) {
            log.error("Failed to generate diff summary for commit: {}", commitHash, e);
            return ResponseEntity.notFound().build();
        }
    }
}
