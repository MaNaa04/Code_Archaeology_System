package com.codearcheology.analysis.enums;

/**
 * Tracks the enrichment pipeline progress for a repository.
 *
 * State machine:
 * PENDING ──► FETCHING_PRS ──► FETCHING_ISSUES ──► LINKING ──► COMPLETED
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

    /** One or more enrichment steps failed. Check application logs. */
    FAILED
}
