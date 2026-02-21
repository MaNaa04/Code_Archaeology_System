package com.codearcheology.analysis.service;

import com.codearcheology.analysis.entity.CommitType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@Slf4j
public class CommitClassificationService {

    // Matches standard conventional commits e.g., "feat(auth): added login" or "fix: resolved crash"
    private static final Pattern CONVENTIONAL_COMMIT_PATTERN =
            Pattern.compile("^(feat|fix|refactor|docs|chore|test)(?:\\(.*?\\))?:.*", Pattern.CASE_INSENSITIVE);


    /**
     * Categorizes a raw commit message into a distinct CommitType.
     */
    @Cacheable(value = "commitClassifications", key = "#commitMessage")
    public CommitType classifyCommit(String commitMessage) {

        log.info("CACHE MISS: Executing heavy classification logic for: '{}'", commitMessage);
        
        if (commitMessage == null || commitMessage.trim().isEmpty()) {
            return CommitType.UNKNOWN;
        }
        String lowerCaseMsg = commitMessage.toLowerCase().trim();

        // Step 1: Strict Regex Matching (Conventional Commits)
        Matcher matcher = CONVENTIONAL_COMMIT_PATTERN.matcher(lowerCaseMsg);
        if (matcher.matches()) {
            String prefix = matcher.group(1);
            return switch (prefix) {
                case "feat" -> CommitType.FEATURE;
                case "fix" -> CommitType.BUGFIX;
                case "refactor" -> CommitType.REFACTOR;
                case "docs" -> CommitType.DOCS;
                case "chore" -> CommitType.CHORE;
                case "test" -> CommitType.TEST;
                default -> CommitType.UNKNOWN;
            };
        }

        // Step 2: Keyword Fallback Heuristics
        // 1. Check for specific domains first (Tests, Docs, Refactors)
        if (lowerCaseMsg.contains("test") || lowerCaseMsg.contains("mock") ||
                lowerCaseMsg.contains("assert")) {
            return CommitType.TEST;
        }

        if (lowerCaseMsg.contains("doc") || lowerCaseMsg.contains("readme") ||
                lowerCaseMsg.contains("comments")) {
            return CommitType.DOCS;
        }

        if (lowerCaseMsg.contains("refactor") || lowerCaseMsg.contains("cleanup") ||
                lowerCaseMsg.contains("clean up") || lowerCaseMsg.contains("optimize")) {
            return CommitType.REFACTOR;
        }

        // 2. Check for bug fixes
        if (lowerCaseMsg.contains("fix") || lowerCaseMsg.contains("resolves") ||
                lowerCaseMsg.contains("closes") || lowerCaseMsg.contains("bug")) {
            return CommitType.BUGFIX;
        }

        // 3. Put generic addition/feature verbs LAST
        if (lowerCaseMsg.contains("add") || lowerCaseMsg.contains("implement") ||
                lowerCaseMsg.contains("feature") || lowerCaseMsg.startsWith("new:")) {
            return CommitType.FEATURE;
        }

        return CommitType.UNKNOWN;

    }

}
