package com.codearcheology.analysis.entity;


import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.ZonedDateTime;

@Entity
@Table(name = "pull_requests")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PullRequest {

        @Id
        @Column(name ="pr_id" , unique = true , nullable = false)
        private long prID; // The actual GitHub PR Number/ID

    @Column(name = "repository_id", nullable = false)
        private long repositoryID; // Links to Developer A's Repository table


        private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

        private String state;

    @Column(name = "created_at")
    private ZonedDateTime createdAt;

    @Column(name = "merged_at")
    private ZonedDateTime mergedAt;

}
