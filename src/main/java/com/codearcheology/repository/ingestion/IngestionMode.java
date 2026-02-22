package com.codearcheology.repository.ingestion;

public enum IngestionMode {

    FULL,          // Small repos (< 50K commits)
    SMART,         // Medium repos (50K - 300K)
    ARCHITECTURE   // Huge repos (> 300K)
}
