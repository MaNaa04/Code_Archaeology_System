# Module 4: The Context Builder (The Brain)

## Goal

Feed the AI **exactly** the right 15 commits and 3 PRs — not 10,000 raw records. Use three parallel search threads, a mathematical scoring engine, and a hard cut-off to produce a noise-free context in **under 2 seconds**.

---

## Current State vs Required State

This is a **completely new subsystem** — nothing in the current codebase addresses it.

| Aspect | Current | Required | Gap |
|--------|---------|----------|-----|
| Thread 1: Postgres FTS | ❌ None | `ts_rank` + GIN index (~5ms) | New |
| Thread 2: Path Search | ❌ None | Find commits touching specific files (~5ms) | New |
| Thread 3: JGit Pickaxe | ❌ None | Search raw diffs for strings (~1.5s) | New |
| Early Exit Optimization | ❌ N/A | Cancel Thread 3 if 1+2 suffice | New |
| Scoring Algorithm | ❌ N/A | Lexical + Impact + Traceability + Recency | New |
| Context Cut-Off | ❌ N/A | Top 15 commits + Top 3 PRs | New |

---

## New Package Structure

```
com.codearcheology.context/
├── controller/
│   └── ContextController.java          # REST endpoint
├── dto/
│   ├── ContextQuery.java               # Input: keywords, paths, search strings
│   ├── ContextResult.java              # Output: scored commits + PRs
│   └── ScoredCommit.java               # Commit with score breakdown
└── service/
    ├── ContextBuilderService.java       # Main orchestrator
    ├── CommitFtsSearchService.java      # Thread 1: Full-text search
    ├── CommitPathSearchService.java     # Thread 2: Path-based search
    ├── JGitPickaxeService.java          # Thread 3: Content search
    └── ContextScoringService.java       # Scoring + cut-off
```

---

## File-by-File New Components

### Phase A: Multi-Pronged Parallel Retrieval

#### [NEW] `ContextQuery.java`

```java
@Data @Builder
public class ContextQuery {
    private List<String> keywords;        // For Thread 1 (FTS)
    private List<String> filePaths;       // For Thread 2 (Path Search)
    private List<String> searchStrings;   // For Thread 3 (Pickaxe)
    private LocalDateTime dateFrom;       // Pickaxe leash
    private LocalDateTime dateTo;
    private List<String> directoryBounds; // Pickaxe leash
}
```

---

#### [NEW] `ScoredCommit.java`

```java
@Data @Builder
public class ScoredCommit {
    private Long commitId;
    private String commitHash;
    private String commitMessage;
    private String authorName;
    private LocalDateTime commitDate;
    private int linesAdded;
    private int linesDeleted;

    // Score breakdown
    private double lexicalScore;      // From ts_rank
    private double impactScore;       // From churn (linesAdded + linesDeleted)
    private double traceabilityBoost; // +15 if linked to PR/Issue
    private double recencyMultiplier; // Newer = higher
    private double totalScore;        // Final computed score

    // Linked metadata
    private boolean hasLinkedPR;
    private boolean hasLinkedIssue;
}
```

---

#### [NEW] `CommitFtsSearchService.java` — Thread 1 (~5ms)

```java
@Service @Slf4j @RequiredArgsConstructor
public class CommitFtsSearchService {
    private final JdbcTemplate jdbcTemplate;

    public List<ScoredCommit> search(Long repositoryId, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return List.of();

        String queryText = String.join(" ", keywords);
        String sql = """
            SELECT c.id, c.commit_hash, c.commit_message, c.author_name,
                   c.commit_date, c.lines_added, c.lines_deleted,
                   ts_rank(c.search_vector, plainto_tsquery('english', ?)) AS rank,
                   EXISTS(SELECT 1 FROM commit_pull_requests cpr WHERE cpr.commit_id = c.id) AS has_pr,
                   EXISTS(SELECT 1 FROM commit_issues ci WHERE ci.commit_id = c.id) AS has_issue
            FROM commits c
            WHERE c.repository_id = ?
              AND c.search_vector @@ plainto_tsquery('english', ?)
            ORDER BY rank DESC
            LIMIT 50
        """;

        return jdbcTemplate.query(sql, (rs, rowNum) -> ScoredCommit.builder()
            .commitId(rs.getLong("id"))
            .commitHash(rs.getString("commit_hash"))
            .commitMessage(rs.getString("commit_message"))
            .authorName(rs.getString("author_name"))
            .commitDate(rs.getTimestamp("commit_date").toLocalDateTime())
            .linesAdded(rs.getInt("lines_added"))
            .linesDeleted(rs.getInt("lines_deleted"))
            .lexicalScore(rs.getDouble("rank"))
            .hasLinkedPR(rs.getBoolean("has_pr"))
            .hasLinkedIssue(rs.getBoolean("has_issue"))
            .build(),
            queryText, repositoryId, queryText
        );
    }
}
```

> **Why `JdbcTemplate` instead of JPA?** `tsvector`, `plainto_tsquery`, and `ts_rank` are PostgreSQL-specific functions that don't map to JPQL.

---

#### [NEW] `CommitPathSearchService.java` — Thread 2 (~5ms)

```java
@Service @Slf4j @RequiredArgsConstructor
public class CommitPathSearchService {
    private final JdbcTemplate jdbcTemplate;

    public List<ScoredCommit> search(Long repositoryId, List<String> filePaths) {
        if (filePaths == null || filePaths.isEmpty()) return List.of();

        // Build LIKE clauses for partial path matching
        String pathConditions = filePaths.stream()
            .map(p -> "cfc.new_path LIKE '%" + p.replace("'", "''") + "%'")
            .collect(Collectors.joining(" OR "));

        String sql = String.format("""
            SELECT DISTINCT c.id, c.commit_hash, c.commit_message, c.author_name,
                   c.commit_date, c.lines_added, c.lines_deleted,
                   EXISTS(SELECT 1 FROM commit_pull_requests cpr WHERE cpr.commit_id = c.id) AS has_pr,
                   EXISTS(SELECT 1 FROM commit_issues ci WHERE ci.commit_id = c.id) AS has_issue
            FROM commits c
            JOIN commit_file_changes cfc ON c.id = cfc.commit_id
            WHERE c.repository_id = ? AND (%s)
            ORDER BY c.commit_date DESC
            LIMIT 50
        """, pathConditions);

        return jdbcTemplate.query(sql, /* row mapper */, repositoryId);
    }
}
```

---

#### [NEW] `JGitPickaxeService.java` — Thread 3 (~1.5s)

```java
@Service @Slf4j @RequiredArgsConstructor
public class JGitPickaxeService {
    private final RepositoryRepository repositoryRepository;

    public List<ScoredCommit> search(Long repositoryId, List<String> searchStrings,
                                      ContextQuery query) {
        if (searchStrings == null || searchStrings.isEmpty()) return List.of();

        Repository repo = repositoryRepository.findById(repositoryId).orElseThrow();
        File repoDir = new File(repo.getClonePath());

        List<ScoredCommit> results = new ArrayList<>();

        try (Git git = Git.open(repoDir);
             RevWalk revWalk = new RevWalk(git.getRepository())) {

            ObjectId head = git.getRepository().resolve("HEAD");
            revWalk.markStart(revWalk.parseCommit(head));

            // Apply date bounds (the "leash")
            if (query.getDateFrom() != null) {
                revWalk.setRevFilter(CommitTimeRevFilter.after(
                    Date.from(query.getDateFrom().atZone(ZoneId.systemDefault()).toInstant())));
            }

            DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE);
            df.setRepository(git.getRepository());

            for (RevCommit commit : revWalk) {
                if (Thread.currentThread().isInterrupted()) break; // Early exit support
                if (commit.getParentCount() == 0) continue;

                RevCommit parent = revWalk.parseCommit(commit.getParent(0).getId());
                List<DiffEntry> diffs = df.scan(parent.getTree(), commit.getTree());

                for (DiffEntry diff : diffs) {
                    // Apply directory bounds
                    String path = diff.getNewPath();
                    if (query.getDirectoryBounds() != null &&
                        query.getDirectoryBounds().stream().noneMatch(path::startsWith)) {
                        continue;
                    }

                    // Search diff content for target strings
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    try (DiffFormatter contentDf = new DiffFormatter(out)) {
                        contentDf.setRepository(git.getRepository());
                        contentDf.format(diff);
                    }
                    String diffText = out.toString(StandardCharsets.UTF_8);

                    for (String searchStr : searchStrings) {
                        if (diffText.contains(searchStr)) {
                            results.add(/* map commit to ScoredCommit */);
                            break; // Found in this commit, move to next
                        }
                    }
                }
                if (results.size() >= 50) break; // Bounded output
            }
        }
        return results;
    }
}
```

---

### Phase B+C: Scoring & Cut-Off

#### [NEW] `ContextScoringService.java`

```java
@Service @Slf4j
public class ContextScoringService {

    private static final double TRACEABILITY_BOOST = 15.0;
    private static final double RECENCY_BASE = 1.05;
    private static final int MAX_COMMITS = 15;
    private static final int MAX_PRS = 3;

    public ContextResult scoreAndCut(Long repoId, List<ScoredCommit> candidates) {
        // 1. Deduplicate by commit hash
        Map<String, ScoredCommit> deduped = new LinkedHashMap<>();
        for (ScoredCommit sc : candidates) {
            deduped.merge(sc.getCommitHash(), sc, (existing, incoming) -> {
                existing.setLexicalScore(Math.max(existing.getLexicalScore(), incoming.getLexicalScore()));
                return existing;
            });
        }

        // 2. Score each candidate
        LocalDateTime now = LocalDateTime.now();
        for (ScoredCommit sc : deduped.values()) {
            // Impact: log-scaled churn
            double churn = sc.getLinesAdded() + sc.getLinesDeleted();
            sc.setImpactScore(Math.log1p(churn) * 2.0);

            // Traceability: linked PR/Issue = massive boost
            if (sc.isHasLinkedPR() || sc.isHasLinkedIssue()) {
                sc.setTraceabilityBoost(TRACEABILITY_BOOST);
            }

            // Recency: decay over months
            long monthsAgo = ChronoUnit.MONTHS.between(sc.getCommitDate(), now);
            sc.setRecencyMultiplier(Math.pow(RECENCY_BASE, -monthsAgo));

            // Total
            sc.setTotalScore(
                sc.getLexicalScore() * 10.0
                + sc.getImpactScore()
                + sc.getTraceabilityBoost()
                + sc.getRecencyMultiplier()
            );
        }

        // 3. Sort and cut
        List<ScoredCommit> sorted = deduped.values().stream()
            .sorted(Comparator.comparing(ScoredCommit::getTotalScore).reversed())
            .limit(MAX_COMMITS)
            .toList();

        // 4. Extract top PRs from linked commits
        // ... query PR details for commits that have linked PRs ...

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
}
```

---

### Orchestrator & REST API

#### [NEW] `ContextBuilderService.java`

```java
@Service @Slf4j @RequiredArgsConstructor
public class ContextBuilderService {
    private final CommitFtsSearchService ftsSearch;
    private final CommitPathSearchService pathSearch;
    private final JGitPickaxeService pickaxeSearch;
    private final ContextScoringService scoringService;

    public ContextResult buildContext(Long repositoryId, ContextQuery query) {
        long start = System.currentTimeMillis();

        // Launch 3 threads simultaneously
        CompletableFuture<List<ScoredCommit>> ftsFuture =
            CompletableFuture.supplyAsync(() -> ftsSearch.search(repositoryId, query.getKeywords()));
        CompletableFuture<List<ScoredCommit>> pathFuture =
            CompletableFuture.supplyAsync(() -> pathSearch.search(repositoryId, query.getFilePaths()));
        CompletableFuture<List<ScoredCommit>> pickaxeFuture =
            CompletableFuture.supplyAsync(() -> pickaxeSearch.search(repositoryId, query.getSearchStrings(), query));

        // Early Exit: cancel Pickaxe if FTS + Path are sufficient
        CompletableFuture.allOf(ftsFuture, pathFuture).thenRun(() -> {
            if (scoringService.isHighConfidence(ftsFuture.join(), pathFuture.join())) {
                pickaxeFuture.cancel(true);
                log.info("Early exit: Pickaxe cancelled (Postgres results sufficient)");
            }
        });

        // Collect results
        List<ScoredCommit> all = new ArrayList<>();
        all.addAll(ftsFuture.join());
        all.addAll(pathFuture.join());
        try { all.addAll(pickaxeFuture.get(2, TimeUnit.SECONDS)); }
        catch (Exception e) { log.info("Pickaxe skipped/timed out"); }

        ContextResult result = scoringService.scoreAndCut(repositoryId, all);

        log.info("Context built in {}ms — {} candidates → {} selected",
            System.currentTimeMillis() - start, all.size(), result.getCommits().size());

        return result;
    }
}
```

---

#### [NEW] `ContextController.java`

```java
@RestController @RequestMapping("/api/context")
@RequiredArgsConstructor
@Tag(name = "Context Builder", description = "AI Context Generation APIs")
public class ContextController {

    private final ContextBuilderService contextBuilderService;

    @PostMapping("/{repositoryId}/build")
    @Operation(summary = "Build AI context",
        description = "Returns top 15 scored commits + top 3 PRs for AI consumption")
    public ResponseEntity<ContextResult> buildContext(
            @PathVariable Long repositoryId,
            @RequestBody ContextQuery query) {
        return ResponseEntity.ok(contextBuilderService.buildContext(repositoryId, query));
    }
}
```

---

## What to Expect After Module 4

### Measurable Outcomes

| Metric | Before | After |
|--------|--------|-------|
| **Search capability** | None — manual browsing only | **Three-pronged parallel search** in under 2s |
| **AI context quality** | Dump all commits → hallucinations | **Surgically scored Top 15 + Top 3 PRs** |
| **Search latency** | N/A | **FTS: ~5ms, Path: ~5ms, Pickaxe: ~1.5s (often cancelled)** |
| **Noise in AI prompt** | 100% (everything or nothing) | **~0%** (mathematically filtered) |

### What You Can Now Do

**API Request:**
```json
POST /api/context/1/build
{
  "keywords": ["authentication", "token", "refresh"],
  "filePaths": ["src/auth/TokenManager.java"],
  "searchStrings": ["synchronized(token)"],
  "dateFrom": "2024-01-01T00:00:00"
}
```

**API Response (simplified):**
```json
{
  "commits": [
    {
      "commitHash": "a3b8f1c",
      "commitMessage": "refactor: migrate token refresh to synchronized block",
      "authorName": "Jane Developer",
      "totalScore": 42.7,
      "lexicalScore": 8.2,
      "impactScore": 12.5,
      "traceabilityBoost": 15.0,
      "recencyMultiplier": 1.05,
      "hasLinkedPR": true
    }
    // ... 14 more
  ],
  "pullRequests": [
    { "prId": 142, "title": "Token refresh redesign" }
    // ... 2 more
  ],
  "totalCandidatesScanned": 847
}
```

The AI receives **15 carefully curated commits** instead of 847 raw candidates. Each commit has a score breakdown explaining *why* it was selected.

### How It Feels

```
User question: "Why was the token refresh changed to use synchronized blocks?"

Thread 1 (FTS, 5ms):     Found 23 commits mentioning "token" and "synchronized"
Thread 2 (Path, 5ms):    Found 12 commits touching TokenManager.java
Thread 3 (Pickaxe):      CANCELLED — high confidence from threads 1+2

Scoring:
  → Commit a3b8f1c scores 42.7 (refactor + linked to PR #142 + high churn)
  → Commit 7d2e4fd scores 38.1 (bugfix + linked to Issue #89)
  → ...13 more ranked commits

Total time: 47ms (Pickaxe was never needed)
```
