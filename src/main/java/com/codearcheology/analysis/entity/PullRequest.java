package com.codearcheology.analysis.entity;

import com.codearcheology.repository.entity.Repository;
import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.domain.Persistable; // ✅ ADD THIS
import java.time.ZonedDateTime;

@Entity
@Table(name = "pull_requests")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PullRequest implements Persistable<Long> { // ✅ ADD THIS

    @Id
    @Column(name ="pr_id" , unique = true , nullable = false)
    private long prID;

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

    // ✅ ADD THESE TWO METHODS to trick Hibernate into batching
    @Override
    public Long getId() {
        return prID;
    }

    @Override
    @Transient
    public boolean isNew() {
        return true; // Forces Hibernate to skip the "SELECT" check and go straight to INSERT
    }
}