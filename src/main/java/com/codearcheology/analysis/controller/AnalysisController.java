package com.codearcheology.analysis.controller;

import com.codearcheology.analysis.entity.CommitType;
import io.swagger.v3.oas.annotations.Operation;
import org.apache.coyote.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Controller for analysis-related operations (Developer B domain)
 */
@RestController
@RequestMapping("/api/v1/analysis")
public class AnalysisController {
    private static final Logger log = LoggerFactory.getLogger(AnalysisController.class);
    // Analysis endpoints will be added here

        @GetMapping("/repo/{repoID}/commits/classified")
        @Operation(summary = "Get Classified Commits", description = "Returns commits for a specific repository, optionally filtered by classification type (e.g., BUGFIX, FEATURE).")
        public ResponseEntity<String> getClassifiedCommits(
                @PathVariable  long repoID,
                @RequestParam(required=false)CommitType type  )
        {
            log.info("Fetching classified commits for repo :{ } , type:{} " , repoID , type);
            // TODO: Wire up service to fetch from DB
            return ResponseEntity.ok("Endpoint ready: Will return commits for repo " + repoID + " filtered by " + type);
        }


    @GetMapping("/repo/{repoId}/issues/linked")
    @Operation(summary = "Get Linked Issues", description = "Returns GitHub issues alongside the specific commits that resolved them.")
    public ResponseEntity<String> getLinkedIssues(@PathVariable Long repoId) {

        log.info("Fetching linked issues for repo: {}", repoId);
        // TODO: Wire up service
        return ResponseEntity.ok("Endpoint ready: Will return linked issues for repo " + repoId);
    }


    @GetMapping("/repo/{repoId}/prs/timeline")
    @Operation(summary = "Get PR Timeline", description = "Returns a chronological timeline of Pull Requests and their merge states.")
    public ResponseEntity<String> getPrTimeline(@PathVariable Long repoId) {

        log.info("Fetching PR timeline for repo: {}", repoId);
        // TODO: Wire up service
        return ResponseEntity.ok("Endpoint ready: Will return PR timeline for repo " + repoId);
    }


    @GetMapping("/commits/{commitHash}/context")
    @Operation(summary = "Get Commit Context", description = "Returns a single commit along with its linked PR, Issue, and heuristic classification.")
    public ResponseEntity<String> getCommitContext(@PathVariable String commitHash) {

        log.info("Fetching context for commit: {}", commitHash);
        // TODO: Wire up service
        return ResponseEntity.ok("Endpoint ready: Will return full context for commit " + commitHash);
    }

    @GetMapping("/repo/{repoId}/hotspots")
    @Operation(summary = "Get Code Hotspots", description = "Placeholder for Phase 3: Returns heavily modified or highly complex files.")
    public ResponseEntity<String> getHotspots(@PathVariable Long repoId) {

        log.info("Fetching hotspots for repo: {}", repoId);
        // TODO: Implement AI hotspot detection service call later
        return ResponseEntity.ok("Endpoint ready: Will return hotspots for repo " + repoId);
    }
}
