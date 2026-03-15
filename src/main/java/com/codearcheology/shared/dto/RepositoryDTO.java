package com.codearcheology.shared.dto;

import com.codearcheology.analysis.enums.EnrichmentStatus;
import lombok.Data;

@Data
public class RepositoryDTO {

    private Long id;
    private String url;
    private String name;
    private String status;
    private Integer totalCommits;

    // Enrichment tracking
    private EnrichmentStatus enrichmentStatus;
    private Integer prCount;
    private Integer issueCount;
}
