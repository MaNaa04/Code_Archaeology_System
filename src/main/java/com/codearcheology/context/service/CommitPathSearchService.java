package com.codearcheology.context.service;

import com.codearcheology.context.dto.ScoredCommit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class CommitPathSearchService {

    private final JdbcTemplate jdbcTemplate;

    private static final int MAX_RESULTS = 50;

    public List<ScoredCommit> search(Long repositoryId, List<String> filePaths) {
        if (filePaths == null || filePaths.isEmpty()) return List.of();

        List<String> validPaths = filePaths.stream()
                .filter(p -> p != null && !p.isBlank())
                .toList();
        if (validPaths.isEmpty()) return List.of();

        String pathConditions = validPaths.stream()
                .map(p -> "cfc.new_path LIKE ?")
                .collect(Collectors.joining(" OR "));

        String sql = String.format("""
            SELECT DISTINCT c.id, c.commit_hash, c.commit_message, c.author_name,
                   c.commit_date, COALESCE(c.lines_added, 0) AS lines_added,
                   COALESCE(c.lines_deleted, 0) AS lines_deleted,
                   EXISTS(SELECT 1 FROM commit_pull_requests cpr WHERE cpr.commit_id = c.id) AS has_pr,
                   EXISTS(SELECT 1 FROM commit_issues ci WHERE ci.commit_id = c.id) AS has_issue
            FROM commits c
            JOIN commit_file_changes cfc ON c.id = cfc.commit_id
            WHERE c.repository_id = ? AND (%s)
            ORDER BY c.commit_date DESC
            LIMIT ?
            """, pathConditions);

        List<Object> args = new ArrayList<>();
        args.add(repositoryId);
        for (String path : validPaths) {
            args.add("%" + path + "%");
        }
        args.add(MAX_RESULTS);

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
                    .hasLinkedPR(rs.getBoolean("has_pr"))
                    .hasLinkedIssue(rs.getBoolean("has_issue"))
                    .build();
        }, args.toArray());
    }
}
