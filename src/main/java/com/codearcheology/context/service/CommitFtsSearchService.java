package com.codearcheology.context.service;

import com.codearcheology.context.dto.ScoredCommit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class CommitFtsSearchService {

    private final JdbcTemplate jdbcTemplate;

    private static final int MAX_RESULTS = 50;

    public List<ScoredCommit> search(Long repositoryId, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return List.of();

        String queryText = String.join(" ", keywords);

        String sql = """
            SELECT c.id, c.commit_hash, c.commit_message, c.author_name,
                   c.commit_date, COALESCE(c.lines_added, 0) AS lines_added,
                   COALESCE(c.lines_deleted, 0) AS lines_deleted,
                   ts_rank(c.search_vector, plainto_tsquery('english', ?)) AS rank,
                   EXISTS(SELECT 1 FROM commit_pull_requests cpr WHERE cpr.commit_id = c.id) AS has_pr,
                   EXISTS(SELECT 1 FROM commit_issues ci WHERE ci.commit_id = c.id) AS has_issue
            FROM commits c
            WHERE c.repository_id = ?
              AND c.search_vector @@ plainto_tsquery('english', ?)
            ORDER BY rank DESC
            LIMIT ?
            """;

        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Timestamp ts = rs.getTimestamp("commit_date");
            return ScoredCommit.builder()
                    .commitId(rs.getLong("id"))
                    .commitHash(rs.getString("commit_hash"))
                    .commitMessage(rs.getString("commit_message"))
                    .authorName(rs.getString("author_name"))
                    .commitDate(ts != null ? ts.toLocalDateTime() : null)
                    .linesAdded(rs.getInt("lines_added"))
                    .linesDeleted(rs.getInt("lines_deleted"))
                    .lexicalScore(rs.getDouble("rank"))
                    .hasLinkedPR(rs.getBoolean("has_pr"))
                    .hasLinkedIssue(rs.getBoolean("has_issue"))
                    .build();
        }, queryText, repositoryId, queryText, MAX_RESULTS);
    }
}
