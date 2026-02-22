package com.codearcheology.analysis.service;

import com.codearcheology.analysis.enums.CommitType;
import lombok.NonNull;
import org.springframework.stereotype.Service;

@Service
public class CommitClassificationService {

    /**
     * Classifies commit based on message content using keyword matching
     * Future: This will be enhanced with AI/ML models by Developer B
     *
     * @param commitMessage The commit message to classify
     * @return CommitType enum (never null, defaults to UNKNOWN)
     */
    public CommitType classify(String commitMessage) {
        if (commitMessage == null || commitMessage.isBlank()) {
            return CommitType.UNKNOWN;
        }

        String message = commitMessage.toLowerCase().trim();

        // Feature detection
        if (message.contains("feat") || message.contains("feature") ||
            message.contains("add") || message.contains("implement")) {
            return CommitType.FEATURE;
        }

        // Bug fix detection
        if (message.contains("fix") || message.contains("bug") ||
            message.contains("hotfix") || message.contains("patch")) {
            return CommitType.BUGFIX;
        }

        // Refactor detection
        if (message.contains("refactor") || message.contains("restructure") ||
            message.contains("rewrite") || message.contains("cleanup")) {
            return CommitType.REFACTOR;
        }

        // Documentation detection
        if (message.contains("doc") || message.contains("readme") ||
            message.contains("comment") || message.contains("documentation")) {
            return CommitType.DOCS;
        }

        // Test detection
        if (message.contains("test") || message.contains("spec") ||
            message.contains("coverage")) {
            return CommitType.TEST;
        }

        // Chore detection
        if (message.contains("chore") || message.contains("build") ||
            message.contains("ci") || message.contains("config") ||
            message.contains("merge") || message.contains("release")) {
            return CommitType.CHORE;
        }

        return CommitType.UNKNOWN;
    }
}
