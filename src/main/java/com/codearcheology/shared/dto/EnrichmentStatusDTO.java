package com.codearcheology.shared.dto;

import com.codearcheology.analysis.enums.EnrichmentStatus;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Response DTO for GET /api/repositories/{id}/enrichment-status.
 *
 * Clients can poll this endpoint to track enrichment progress in real time.
 * Once {@code enrichmentStatus == COMPLETED}, {@code prCount} and
 * {@code issueCount} reflect the final persisted totals.
 */
@Data
@Builder
public class EnrichmentStatusDTO {

    private Long repositoryId;
    private String repositoryName;

    /** Current stage in the enrichment pipeline. */
    private EnrichmentStatus enrichmentStatus;

    /** When the enrichment pipeline was started (null if PENDING). */
    private LocalDateTime enrichmentStartedAt;

    /** When the enrichment pipeline finished (null until COMPLETED or FAILED). */
    private LocalDateTime enrichmentCompletedAt;

    /** Total PRs saved for this repository so far. */
    private Integer prCount;

    /** Total Issues saved for this repository so far. */
    private Integer issueCount;

    /** Human-readable message describing the current state. */
    private String message;
}
