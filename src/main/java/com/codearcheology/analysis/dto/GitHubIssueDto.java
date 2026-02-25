package com.codearcheology.analysis.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import java.time.ZonedDateTime;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class GitHubIssueDto {
    private Long id;
    private Long number;
    private String title;
    private String body;
    private String state;

    @JsonProperty("pull_request")
    private PullRequestInfo pullRequest;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PullRequestInfo {
        private String url;
        private String html_url; // Used to filter out PRs from the Issues endpoint
    }
    @JsonProperty("created_at")
    private ZonedDateTime createdAt;
}