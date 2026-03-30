package com.codearcheology.analysis.enums;

/**
 * Tracks the enrichment pipeline progress for a repository.
 *
 * State machine:
 * PENDING ──► FETCHING_PRS ──► FETCHING_ISSUES ──► LINKING ──► COMPLETED
 *                                                          ──► PARTIAL (some data missing)
 * │
 * (any stage can fall to) ▼
 * FAILED
 */
public enum EnrichmentStatus {

    /** Initial state — enrichment has never been triggered. */
    PENDING,

    /** Actively fetching Pull Requests from the GitHub API. */
    FETCHING_PRS,

    /** Actively fetching Issues from the GitHub API. */
    FETCHING_ISSUES,

    /** PRs and Issues are saved; running commit-to-PR/Issue linking. */
    LINKING,

    /**
     * All enrichment steps succeeded. PR count and Issue count are now accurate.
     */
    COMPLETED,

    /**
     * Enrichment completed but with partial data — some PRs/Issues might be missing
     * due to API errors (e.g., 504 timeouts). Check application logs for details.
     */
    PARTIAL,

    /** One or more enrichment steps failed catastrophically. Check application logs. */
    FAILED
}
