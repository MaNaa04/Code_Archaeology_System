package com.codearcheology.analysis.entity;


import com.codearcheology.repository.entity.Repository;
import jakarta.persistence.*;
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

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repository_id", nullable = false)
    private Repository repository;


        private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

        private String state;

    @Column(name = "created_at")
    private ZonedDateTime createdAt;

    @Column(name = "merged_at")
    private ZonedDateTime mergedAt;

}
