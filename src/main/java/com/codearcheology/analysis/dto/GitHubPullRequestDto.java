package com.codearcheology.analysis.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import java.time.ZonedDateTime;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
/*
 * The @JsonIgnoreProperties(ignoreUnknown = true) annotation prevents Jackson
 * from crashing when it sees fields you haven't mapped.
 */
public class GitHubPullRequestDto {

    private Long id;
    private Long number;
    private String title;
    private String body;
    private String state;

    @JsonProperty("created_at")
    private ZonedDateTime createdAt;

    @JsonProperty("merged_at")
    private ZonedDateTime mergedAt;

    @JsonProperty("updated_at")
    private ZonedDateTime updatedAt;

}
