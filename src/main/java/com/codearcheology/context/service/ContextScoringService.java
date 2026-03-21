package com.codearcheology.context.service;

import com.codearcheology.context.dto.ContextResult;
import com.codearcheology.context.dto.ScoredCommit;
import com.codearcheology.context.dto.ScoredPullRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@Slf4j
@RequiredArgsConstructor
public class ContextScoringService {

    private final JdbcTemplate jdbcTemplate;

    private static final double TRACEABILITY_BOOST = 15.0;
    private static final double RECENCY_BASE = 1.05;
    private static final int MAX_COMMITS = 15;
    private static final int MAX_PRS = 3;

    public ContextResult scoreAndCut(Long repositoryId, List<ScoredCommit> candidates) {
        Map<String, ScoredCommit> deduped = new LinkedHashMap<>();
        for (ScoredCommit sc : candidates) {
            if (sc.getCommitHash() == null) continue;
            deduped.merge(sc.getCommitHash(), sc, (existing, incoming) -> {
                existing.setLexicalScore(Math.max(existing.getLexicalScore(), incoming.getLexicalScore()));
                if (incoming.isHasLinkedPR()) existing.setHasLinkedPR(true);
                if (incoming.isHasLinkedIssue()) existing.setHasLinkedIssue(true);
                if (incoming.getCommitId() != null && existing.getCommitId() == null) {
                    existing.setCommitId(incoming.getCommitId());
                }
                if (existing.getLinesAdded() == 0 && incoming.getLinesAdded() > 0) {
                    existing.setLinesAdded(incoming.getLinesAdded());
                    existing.setLinesDeleted(incoming.getLinesDeleted());
                }
                return existing;
            });
        }

        LocalDateTime now = LocalDateTime.now();
        for (ScoredCommit sc : deduped.values()) {
            double churn = sc.getLinesAdded() + sc.getLinesDeleted();
            sc.setImpactScore(Math.log1p(churn) * 2.0);

            if (sc.isHasLinkedPR() || sc.isHasLinkedIssue()) {
                sc.setTraceabilityBoost(TRACEABILITY_BOOST);
            }

            if (sc.getCommitDate() != null) {
                long monthsAgo = ChronoUnit.MONTHS.between(sc.getCommitDate(), now);
                sc.setRecencyMultiplier(Math.pow(RECENCY_BASE, -monthsAgo));
            } else {
                sc.setRecencyMultiplier(0.5);
            }

            sc.setTotalScore(
                    sc.getLexicalScore() * 10.0
                    + sc.getImpactScore()
                    + sc.getTraceabilityBoost()
                    + sc.getRecencyMultiplier()
            );
        }

        List<ScoredCommit> sorted = deduped.values().stream()
                .sorted(Comparator.comparing(ScoredCommit::getTotalScore).reversed())
                .limit(MAX_COMMITS)
                .toList();

        List<ScoredPullRequest> topPRs = extractTopPRs(sorted);

        return ContextResult.builder()
                .commits(sorted)
                .pullRequests(topPRs)
                .totalCandidatesScanned(candidates.size())
                .build();
    }

    public boolean isHighConfidence(List<ScoredCommit> fts, List<ScoredCommit> path) {
        if (fts.isEmpty() && path.isEmpty()) return false;
        double topScore = Stream.concat(fts.stream(), path.stream())
                .mapToDouble(ScoredCommit::getLexicalScore)
                .max().orElse(0);
        int totalResults = fts.size() + path.size();
        return topScore > 0.3 && totalResults >= 10;
    }

    private List<ScoredPullRequest> extractTopPRs(List<ScoredCommit> commits) {
        List<Long> commitIdsWithPR = commits.stream()
                .filter(ScoredCommit::isHasLinkedPR)
                .map(ScoredCommit::getCommitId)
                .filter(Objects::nonNull)
                .toList();

        if (commitIdsWithPR.isEmpty()) return List.of();

        String placeholders = commitIdsWithPR.stream()
                .map(id -> "?")
                .collect(Collectors.joining(", "));

        String sql = String.format("""
            SELECT DISTINCT pr.pr_id, pr.title, pr.body, pr.state
            FROM pull_requests pr
            JOIN commit_pull_requests cpr ON pr.pr_id = cpr.pr_id
            WHERE cpr.commit_id IN (%s)
            ORDER BY pr.pr_id DESC
            LIMIT ?
            """, placeholders);

        List<Object> args = new ArrayList<>(commitIdsWithPR);
        args.add(MAX_PRS);

        return jdbcTemplate.query(sql, (rs, rowNum) -> ScoredPullRequest.builder()
                .prId(rs.getLong("pr_id"))
                .title(rs.getString("title"))
                .body(rs.getString("body"))
                .state(rs.getString("state"))
                .build(), args.toArray());
    }
}
