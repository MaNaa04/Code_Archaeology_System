# Code Archaeology System — Codebase vs Implementation Plan Analysis

## Overview

This document analyzes the existing Spring Boot codebase (59 Java files, 6 Flyway migrations) against the proposed 5-module implementation plan. The plan fundamentally shifts the system from a **heavy-storage** model (diffs in Postgres) to a **lean-index** model (Git as deep storage, Postgres as metadata index with FTS).

> [!IMPORTANT]
> The current codebase has a solid foundation (bare clone, batch ingestion, enrichment pipeline, background diff backfill) but is **missing 4 major subsystems** that the plan requires: FTS/tsvector indexing, Tree-sitter AST parsing, the Context Builder (multi-threaded retrieval engine), and the JIT Fetcher with guardrails.

---

## Summary of Changes

| Category | Count | Description |
|----------|-------|-------------|
| **Files to Modify** | 14 | Schema, entities, services, repositories, configs |
| **New Files to Create** | ~18 | New services, entities, DTOs, migration, config, controller |
| **Files to Remove/Deprecate** | 2 | [DiffBackfillJob](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java#27-136), `diff_content` column |
| **New Dependencies** | 1 | Tree-sitter Java bindings (via JNI or subprocess) |

---

## Module 1: The Storage Philosophy (The Foundation)

### Alignment Assessment

| Aspect | Current State | Plan Requirement | Status |
|--------|---------------|-----------------|--------|
| Bare Git clone | ✅ [cloneRepositoryBare()](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java#69-106) in [GitIngestionService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java#36-330) | Bare clone as deep storage | ✅ Aligned |
| `diff_content` TEXT column | ⚠️ Exists in `commit_file_changes` | Must be removed | ❌ Gap |
| `tsvector` columns | Not present | Needed on `commits`, `pull_requests`, `issues` | ❌ Gap |
| GIN indexes | Not present | Required for FTS on `tsvector` columns | ❌ Gap |
| Historical function tables | Not present | Plan says "delete" — nothing to delete | ✅ N/A |

### Required Changes

---

#### [MODIFY] [V7__storage_philosophy_upgrade.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V7__storage_philosophy_upgrade.sql)

**New Flyway migration** to implement the storage philosophy:

```sql
-- 1. Drop diff_content column (anti-pattern: storing diffs in Postgres)
ALTER TABLE commit_file_changes DROP COLUMN IF EXISTS diff_content;

-- 2. Add tsvector columns for Full-Text Search
ALTER TABLE commits ADD COLUMN IF NOT EXISTS search_vector tsvector;
ALTER TABLE pull_requests ADD COLUMN IF NOT EXISTS search_vector tsvector;
ALTER TABLE issues ADD COLUMN IF NOT EXISTS search_vector tsvector;

-- 3. Create GIN indexes for lightning-fast FTS
CREATE INDEX IF NOT EXISTS idx_commits_fts ON commits USING GIN (search_vector);
CREATE INDEX IF NOT EXISTS idx_prs_fts ON pull_requests USING GIN (search_vector);
CREATE INDEX IF NOT EXISTS idx_issues_fts ON issues USING GIN (search_vector);

-- 4. Add composite index for path-based commit search (Module 4 Thread 2)
CREATE INDEX IF NOT EXISTS idx_file_changes_path_commit
    ON commit_file_changes(commit_id, new_path);

-- 5. Create trigger functions to auto-populate tsvector on INSERT/UPDATE
CREATE OR REPLACE FUNCTION update_commit_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector := to_tsvector('english', COALESCE(NEW.commit_message, ''));
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_commit_search_vector
    BEFORE INSERT OR UPDATE ON commits
    FOR EACH ROW EXECUTE FUNCTION update_commit_search_vector();

CREATE OR REPLACE FUNCTION update_pr_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector :=
        setweight(to_tsvector('english', COALESCE(NEW.title, '')), 'A') ||
        setweight(to_tsvector('english', COALESCE(NEW.body, '')), 'B');
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_pr_search_vector
    BEFORE INSERT OR UPDATE ON pull_requests
    FOR EACH ROW EXECUTE FUNCTION update_pr_search_vector();

CREATE OR REPLACE FUNCTION update_issue_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector :=
        setweight(to_tsvector('english', COALESCE(NEW.title, '')), 'A') ||
        setweight(to_tsvector('english', COALESCE(NEW.body, '')), 'B');
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_issue_search_vector
    BEFORE INSERT OR UPDATE ON issues
    FOR EACH ROW EXECUTE FUNCTION update_issue_search_vector();

-- 6. Backfill existing data
UPDATE commits SET search_vector = to_tsvector('english', COALESCE(commit_message, ''));
UPDATE pull_requests SET search_vector =
    setweight(to_tsvector('english', COALESCE(title, '')), 'A') ||
    setweight(to_tsvector('english', COALESCE(body, '')), 'B');
UPDATE issues SET search_vector =
    setweight(to_tsvector('english', COALESCE(title, '')), 'A') ||
    setweight(to_tsvector('english', COALESCE(body, '')), 'B');
```

**Why**: This is the cornerstone migration. DB triggers auto-populate `tsvector` columns on every insert/update, so your Java code never has to manually compute search vectors. GIN indexes enable sub-5ms full-text queries.

---

#### [MODIFY] [CommitFileChange.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitFileChange.java)

```diff
 // Remove these two fields (lines 42-49):
-    @Column(name = "diff_content", columnDefinition = "TEXT")
-    private String diffContent; // will remain NULL - lazy diff strategy
-
-    @Column(name = "diff_computed", nullable = false)
-    private Boolean diffComputed = false;
```

**Why**: The plan eliminates `diff_content` from Postgres entirely — diffs are fetched JIT from Git. The `diff_computed` flag also becomes unnecessary.

---

#### [MODIFY] [Commit.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Commit.java)

- Add `linesAdded` and `linesDeleted` aggregate fields (currently only on [CommitFileChange](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitFileChange.java#9-51))
- These are needed for the Context Builder's **Impact Score** calculation without joining to `commit_file_changes`

```diff
+    @Column(name = "lines_added")
+    private Integer linesAdded = 0;
+
+    @Column(name = "lines_deleted")
+    private Integer linesDeleted = 0;
```

**Why**: Module 4 scores commits by `linesAdded + linesDeleted`. Having this at the commit level avoids an expensive JOIN during retrieval.

---

#### [DELETE] [DiffBackfillJob.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java)

**Why**: The background diff backfill job computes `linesAdded`/`linesDeleted` by opening Git and doing per-file diffs. The new plan computes this **inline during the Lightweight Sweep** (Module 2, Step 2) and fetches actual diffs JIT. This 135-line class becomes dead code.

**Impact on callers**: Remove calls in [RepositoryService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java) at lines 136 and 339:
```diff
-    // 🔥 NEW: Trigger the background diff math instantly!
-    diffBackfillJob.triggerBackgroundProcessing();
```

---

## Module 2: The Ingestion Engine (HEAD-First Processing)

### Alignment Assessment

| Aspect | Current State | Plan Requirement | Status |
|--------|---------------|-----------------|--------|
| Bare clone (Step 1) | ✅ [cloneRepositoryBare()](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java#69-106) | JGit bare clone | ✅ Aligned |
| Lightweight Sweep (Step 2) | ⚠️ Walks history but sets `linesAdded=0` | Must compute `linesAdded`/`linesDeleted` inline | ❌ Gap |
| HEAD-First AST Parse (Step 3) | ❌ Not implemented | Tree-sitter parse of HEAD files → `function_entities` | ❌ Major Gap |
| Ingestion speed target | ⚠️ Variable (depends on mode) | Under 30 seconds | ⚠️ Needs validation |
| `function_entities` table | ❌ Not present | Table for storing parsed functions | ❌ Major Gap |

### Required Changes

---

#### [MODIFY] [GitIngestionService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java)

**Current problem** (lines 261-263):
```java
// 🔥 CRITICAL: Lines are set to 0 to avoid "Missing Blob" errors
change.setLinesAdded(0);
change.setLinesDeleted(0);
```

**Required change**: Replace this stub with actual line-count computation using JGit's `EditList`:

```java
// Compute lines added/deleted from EditList (no blob loading needed for stats)
try {
    EditList edits = df.toFileHeader(diff).toEditList();
    int added = 0, deleted = 0;
    for (Edit edit : edits) {
        added += edit.getLengthB();
        deleted += edit.getLengthA();
    }
    change.setLinesAdded(added);
    change.setLinesDeleted(deleted);
} catch (Exception e) {
    // Fallback for shallow/partial clones
    change.setLinesAdded(0);
    change.setLinesDeleted(0);
}
```

**Also**: After processing all diffs for a commit, aggregate `linesAdded`/`linesDeleted` into the [Commit](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Commit.java#10-65) entity for fast Impact Score lookups.

**Why**: The Lightweight Sweep MUST compute churn metrics inline. Setting them to `0` defeats the entire Hotspot/Churn analytics that Module 4 depends on.

---

#### [NEW] [FunctionEntity.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/FunctionEntity.java)

```java
@Entity
@Table(name = "function_entities")
public class FunctionEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repository_id", nullable = false)
    private Repository repository;

    @Column(name = "file_path", nullable = false, length = 1000)
    private String filePath;

    @Column(name = "function_name", nullable = false)
    private String functionName;

    @Column(name = "language", length = 50)
    private String language;

    @Column(name = "start_line")
    private Integer startLine;

    @Column(name = "end_line")
    private Integer endLine;

    @Column(name = "signature", columnDefinition = "TEXT")
    private String signature;  // e.g., "public void processRepository(String, Long)"

    @Column(name = "commit_hash", length = 40)
    private String commitHash; // The HEAD commit hash when this was parsed

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
```

**Why**: Module 2 Step 3 requires storing the parsed function map of the current HEAD. This table holds the output of Tree-sitter parsing.

---

#### [NEW] [V8__create_function_entities.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V8__create_function_entities.sql)

```sql
CREATE TABLE IF NOT EXISTS function_entities (
    id BIGSERIAL PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    file_path VARCHAR(1000) NOT NULL,
    function_name VARCHAR(500) NOT NULL,
    language VARCHAR(50),
    start_line INTEGER,
    end_line INTEGER,
    signature TEXT,
    commit_hash VARCHAR(40),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_func_entity_repo ON function_entities(repository_id);
CREATE INDEX idx_func_entity_path ON function_entities(repository_id, file_path);
CREATE INDEX idx_func_entity_name ON function_entities(function_name);
```

---

#### [NEW] [TreeSitterParserService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/TreeSitterParserService.java)

This is the **Universal Tree-sitter Parser** mentioned in Module 2 Step 3. It should:

1. Accept a bare Git repository path and a commit hash (HEAD)
2. Walk the file tree of the HEAD commit using JGit `TreeWalk`
3. For each source file ([.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/AsyncConfig.java), `.py`, `.js`, `.ts`, `.go`, `.rs`, etc.):
   - Extract file content from Git object store using `ObjectLoader`
   - Run it through Tree-sitter to extract function/method declarations
   - Save results to `function_entities` table
4. Skip non-source files (images, binaries, configs)

```java
@Service
@Slf4j
@RequiredArgsConstructor
public class TreeSitterParserService {

    private final FunctionEntityRepository functionEntityRepository;

    // Supported language extensions
    private static final Map<String, String> LANGUAGE_MAP = Map.of(
        "java", "java", "py", "python", "js", "javascript",
        "ts", "typescript", "go", "go", "rs", "rust"
    );

    public void parseHeadCommit(Git git, Long repositoryId) {
        // 1. Resolve HEAD
        // 2. TreeWalk over HEAD tree
        // 3. For each source file → extract functions via Tree-sitter
        // 4. Batch save to function_entities
    }
}
```

> [!WARNING]
> Tree-sitter requires native bindings. Options:
> 1. **JNI wrapper** — [tree-sitter-java](https://github.com/AstroTechies/tree-sitter-java-bindings) (experimental)
> 2. **Subprocess** — Install `tree-sitter` CLI, invoke via `ProcessBuilder`, parse JSON output
> 3. **GraalVM polyglot** — Run tree-sitter's Node.js bindings via GraalVM
>
> Recommendation: Start with **subprocess approach** for fastest time-to-market. Wrap it behind the `TreeSitterParserService` interface so you can swap implementations later.

---

#### [NEW] [FunctionEntityRepository.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/repository/FunctionEntityRepository.java)

```java
public interface FunctionEntityRepository extends JpaRepository<FunctionEntity, Long> {
    List<FunctionEntity> findByRepositoryId(Long repositoryId);
    List<FunctionEntity> findByRepositoryIdAndFilePath(Long repositoryId, String filePath);
    void deleteByRepositoryId(Long repositoryId); // Clear before re-parse
}
```

---

#### [MODIFY] [RepositoryService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java)

After `gitIngestionService.processRepository()` completes at line 104, add the HEAD-first AST parse:

```diff
  gitIngestionService.processRepository(repoUrl, repo.getId());

+ // 🔥 Step 3: HEAD-First AST Parse (Module 2)
+ try (Git git = Git.open(Path.of(storageConfig.getPath(), "repo-" + repo.getId()).toFile())) {
+     treeSitterParserService.parseHeadCommit(git, repo.getId());
+ }
```

**Also remove** the [DiffBackfillJob](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java#27-136) trigger at line 136.

---

## Module 4: The Context Builder (The Brain)

### Alignment Assessment

This is a **completely new subsystem** — nothing in the current codebase addresses it.

| Aspect | Current State | Plan Requirement | Status |
|--------|---------------|-----------------|--------|
| Postgres FTS (Thread 1) | ❌ No tsvector/GIN | `ts_rank` scoring with GIN index | ❌ New |
| Path Search (Thread 2) | ❌ No path-based commit search | Find commits touching specific files | ❌ New |
| JGit Pickaxe (Thread 3) | ❌ Not implemented | `git log -S` equivalent via JGit | ❌ New |
| Early Exit Optimization | ❌ N/A | Cancel Thread 3 if 1+2 suffice | ❌ New |
| Scoring Algorithm | ❌ N/A | Lexical + Impact + Traceability + Recency | ❌ New |
| Context Cut-Off | ❌ N/A | Top 15 commits + Top 3 PRs | ❌ New |

### New Files Required

---

#### [NEW] [ContextBuilderService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextBuilderService.java)

This is the **central orchestrator** — the most complex new service:

```java
@Service
@Slf4j
@RequiredArgsConstructor
public class ContextBuilderService {

    private final CommitFtsSearchService ftsSearchService;      // Thread 1
    private final CommitPathSearchService pathSearchService;    // Thread 2
    private final JGitPickaxeService pickaxeService;           // Thread 3
    private final ContextScoringService scoringService;

    /**
     * Build context for the AI by running three parallel retrieval threads,
     * scoring results, and returning the top 15 commits + top 3 PRs.
     */
    public ContextResult buildContext(Long repositoryId, ContextQuery query) {
        CompletableFuture<List<ScoredCommit>> ftsFuture =
            CompletableFuture.supplyAsync(() ->
                ftsSearchService.search(repositoryId, query.getKeywords()));

        CompletableFuture<List<ScoredCommit>> pathFuture =
            CompletableFuture.supplyAsync(() ->
                pathSearchService.search(repositoryId, query.getFilePaths()));

        CompletableFuture<List<ScoredCommit>> pickaxeFuture =
            CompletableFuture.supplyAsync(() ->
                pickaxeService.search(repositoryId, query.getSearchStrings(),
                                      query.getDateBounds(), query.getDirectoryBounds()));

        // Early Exit: If FTS + Path return high-confidence results, cancel Pickaxe
        CompletableFuture.allOf(ftsFuture, pathFuture).thenRun(() -> {
            List<ScoredCommit> ftsResults = ftsFuture.join();
            List<ScoredCommit> pathResults = pathFuture.join();
            if (scoringService.isHighConfidence(ftsResults, pathResults)) {
                pickaxeFuture.cancel(true);
                log.info("Early exit: Pickaxe search cancelled (Postgres results sufficient)");
            }
        });

        // Collect all results (pickaxe may be empty if cancelled)
        List<ScoredCommit> allCandidates = new ArrayList<>();
        allCandidates.addAll(ftsFuture.join());
        allCandidates.addAll(pathFuture.join());
        try {
            allCandidates.addAll(pickaxeFuture.get(2, TimeUnit.SECONDS));
        } catch (CancellationException | TimeoutException e) {
            log.info("Pickaxe search skipped or timed out");
        }

        // Score, sort, and cut
        return scoringService.scoreAndCut(repositoryId, allCandidates);
    }
}
```

---

#### [NEW] [CommitFtsSearchService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitFtsSearchService.java)

Thread 1 — Uses Postgres `tsvector` + `ts_rank` for ~5ms keyword search:

```java
@Service
public class CommitFtsSearchService {
    private final JdbcTemplate jdbcTemplate;

    public List<ScoredCommit> search(Long repositoryId, List<String> keywords) {
        String tsQuery = String.join(" & ", keywords); // AND search
        String sql = """
            SELECT id, commit_hash, commit_message, lines_added, lines_deleted,
                   ts_rank(search_vector, plainto_tsquery('english', ?)) AS rank
            FROM commits
            WHERE repository_id = ?
              AND search_vector @@ plainto_tsquery('english', ?)
            ORDER BY rank DESC
            LIMIT 50
        """;
        // Execute and map to ScoredCommit with lexicalScore = rank
    }
}
```

**Why**: Native SQL with `@JdbcTemplate` (not JPA) because `tsvector` operations are PostgreSQL-specific and don't map cleanly to JPQL.

---

#### [NEW] [CommitPathSearchService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitPathSearchService.java)

Thread 2 — Find commits that touched specific file paths:

```java
@Service
public class CommitPathSearchService {

    public List<ScoredCommit> search(Long repositoryId, List<String> filePaths) {
        // Query: SELECT DISTINCT c.* FROM commits c
        //        JOIN commit_file_changes cfc ON c.id = cfc.commit_id
        //        WHERE cfc.new_path IN (:filePaths)
        //        AND c.repository_id = :repositoryId
    }
}
```

---

#### [NEW] [JGitPickaxeService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JGitPickaxeService.java)

Thread 3 — `git log -S` equivalent using JGit's `DiffCommand` with string search:

```java
@Service
public class JGitPickaxeService {
    private final RepositoryRepository repositoryRepository;

    public List<ScoredCommit> search(Long repositoryId, List<String> searchStrings,
                                      DateRange dateBounds, List<String> directoryBounds) {
        // 1. Open bare Git repo via clone_path
        // 2. RevWalk with date/path filters
        // 3. For each commit, DiffFormatter → search content for searchStrings
        // 4. Bounded by dateBounds and directoryBounds (the "leash")
        // 5. Max 1.5s execution time via Thread interrupt
    }
}
```

---

#### [NEW] [ContextScoringService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextScoringService.java)

Phase B+C — The intelligence filter:

```java
@Service
public class ContextScoringService {

    private static final int TRACEABILITY_BOOST = 15;
    private static final double RECENCY_MULTIPLIER = 1.2;

    public ContextResult scoreAndCut(Long repoId, List<ScoredCommit> candidates) {
        // Deduplicate by commit hash
        // For each candidate compute:
        //   totalScore = lexicalScore
        //              + impactScore(linesAdded + linesDeleted)
        //              + traceabilityBoost (linked PR/Issue → +15)
        //              + recencyMultiplier (newer = higher)
        // Sort by totalScore DESC
        // Return top 15 commits + top 3 PRs
    }

    public boolean isHighConfidence(List<ScoredCommit> fts, List<ScoredCommit> path) {
        // If top result has ts_rank > 0.5 and we have 10+ results, high confidence
    }
}
```

---

#### [NEW] Supporting DTOs and Models

| File | Purpose |
|------|---------|
| `context/dto/ContextQuery.java` | Input DTO: keywords, filePaths, searchStrings, dateBounds |
| `context/dto/ContextResult.java` | Output DTO: top commits + top PRs + metadata |
| `context/dto/ScoredCommit.java` | Commit with scoring fields (lexical, impact, traceability, total) |
| `context/controller/ContextController.java` | REST endpoint `POST /api/context/build` |

---

## Module 5: The Time Machine (JIT Fetcher & Guardrails)

### Alignment Assessment

| Aspect | Current State | Plan Requirement | Status |
|--------|---------------|-----------------|--------|
| JIT Diff Fetching | ✅ [OnDemandDiffService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java#27-181) exists | JIT fetcher for commit+file | ⚠️ Partial |
| Size Limit guard | ❌ Not implemented | `getSize() > 150000` → reject | ❌ Gap |
| Path Blocklist guard | ❌ Not implemented | `node_modules`, `.min.js` → reject | ❌ Gap |
| Heuristic Check guard | ❌ Not implemented | Single line > 1000 chars → reject | ❌ Gap |
| AST Parsing of fetched file | ❌ Not implemented | Tree-sitter function extraction | ❌ Gap |

### Required Changes

---

#### [MODIFY] [OnDemandDiffService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java) → Refactor into [JitFetcherService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JitFetcherService.java)

> [!NOTE]
> The existing [OnDemandDiffService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java#27-181) fetches full commit diffs but lacks guardrails. The plan requires a **file-level** fetcher (commitHash + filePath) with three-tier safety checks.

```java
@Service
@Slf4j
public class JitFetcherService {

    private static final long MAX_FILE_SIZE = 150_000;  // 150KB
    private static final int MAX_LINE_LENGTH = 1_000;
    private static final Set<String> BLOCKED_PATHS = Set.of(
        "node_modules", ".min.js", ".min.css", "vendor/", "dist/",
        ".lock", ".map", ".bundle.js"
    );

    /**
     * Fetches a single file's content from Git at a specific commit.
     * Returns null if any guardrail trips.
     */
    public String fetchFileContent(String clonePath, String commitHash, String filePath) {
        // Guardrail 1: Path Blocklist
        if (BLOCKED_PATHS.stream().anyMatch(filePath::contains)) {
            log.warn("BLOCKED: {} matches blocklist", filePath);
            return null;
        }

        // Open Git repo, resolve commit, TreeWalk to find file
        try (Git git = Git.open(new File(clonePath))) {
            ObjectLoader loader = /* ... resolve via TreeWalk ... */;

            // Guardrail 2: Size Limit
            if (loader.getSize() > MAX_FILE_SIZE) {
                log.warn("BLOCKED: {} is {} bytes (limit {})", filePath, loader.getSize(), MAX_FILE_SIZE);
                return null;
            }

            String content = new String(loader.getBytes(), StandardCharsets.UTF_8);

            // Guardrail 3: Heuristic (minified code detection)
            for (String line : content.split("\n")) {
                if (line.length() > MAX_LINE_LENGTH) {
                    log.warn("BLOCKED: {} has line exceeding {} chars (likely minified)", filePath, MAX_LINE_LENGTH);
                    return null;
                }
            }

            return content;
        }
    }
}
```

**Why**: The existing [OnDemandDiffService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java#27-181) generates full diffs without any safety checks. The plan requires atomic file content retrieval with hard guardrails to prevent server crashes on large/minified files.

---

## Files That Need No Modification

These files are already aligned with the plan or are orthogonal:

| File | Reason |
|------|--------|
| [CommitClassificationService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/CommitClassificationService.java) | Commit classification is independent of the plan |
| [CommitLinkingService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/CommitLinkingService.java) | PR/Issue linking is already implemented correctly |
| [EnrichmentService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/EnrichmentService.java) | Enrichment pipeline works as-is |
| [GitHubApiClient.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/GitHubApiClient.java) | GitHub API fetching is complete |
| [WebClientConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/WebClientConfig.java) | GitHub auth config is correct |
| [RedisConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/RedisConfig.java) | Redis caching is orthogonal |
| [OpenApiConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/OpenApiConfig.java) | Swagger config unchanged |
| [StorageConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/StorageConfig.java) | Storage path config is fine |
| All analysis DTOs | `GitHubCommitDto`, `GitHubIssueDto`, `GitHubPullRequestDto` — unchanged |
| All analysis repositories | `IssueRepository`, `PullRequestRepository` — unchanged |
| All [CommitIssue](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitIssue.java#11-39)/[CommitPullRequest](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitPullRequest.java#11-39) entities | Already correctly model M2M relationships |
| [AdminController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/controller/AdminController.java) | Admin operations unchanged |
| [CommitController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/controller/CommitController.java) | Commit fetching endpoints unchanged |
| [CommitDiffController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/controller/CommitDiffController.java) | Can remain for backward compat or redirect to JIT |

---

## Updated System Architecture

```mermaid
graph TD
    subgraph "Module 1: Storage"
        GIT["Git Bare Clone<br/>(Deep Storage)"]
        PG["PostgreSQL<br/>(Metadata Index)"]
        FTS["tsvector + GIN<br/>(FTS Engine)"]
    end

    subgraph "Module 2: Ingestion"
        CLONE["Step 1: Bare Clone<br/>(JGit)"]
        SWEEP["Step 2: Lightweight Sweep<br/>(linesAdded/Deleted + tsvector)"]
        AST["Step 3: HEAD-First Parse<br/>(Tree-sitter → function_entities)"]
    end

    subgraph "Module 4: Context Builder"
        T1["Thread 1: FTS<br/>(ts_rank, ~5ms)"]
        T2["Thread 2: Path Search<br/>(~5ms)"]
        T3["Thread 3: Pickaxe<br/>(JGit, ~1.5s)"]
        SCORE["Scoring Engine<br/>(Lexical + Impact + Traceability + Recency)"]
        CUT["Cut-Off<br/>(Top 15 + Top 3 PRs)"]
    end

    subgraph "Module 5: Time Machine"
        JIT["JIT Fetcher<br/>(commitHash + filePath)"]
        GUARD["Three-Tier Guardrails<br/>(Size/Path/Heuristic)"]
        PARSE["AST Extract<br/>(Function-level)"]
    end

    CLONE --> GIT
    SWEEP --> PG
    SWEEP --> FTS
    AST --> PG

    T1 --> FTS
    T2 --> PG
    T3 --> GIT
    T1 --> SCORE
    T2 --> SCORE
    T3 --> SCORE
    SCORE --> CUT

    CUT --> JIT
    JIT --> GUARD
    GUARD --> GIT
    GUARD --> PARSE
```

---

## Complete New Files Checklist

| # | File Path | Module | Purpose |
|---|-----------|--------|---------|
| 1 | `db/migration/V7__storage_philosophy_upgrade.sql` | 1 | tsvector, GIN, drop diff_content |
| 2 | `db/migration/V8__create_function_entities.sql` | 2 | function_entities table |
| 3 | `db/migration/V9__add_commit_line_counts.sql` | 2 | `lines_added`/`lines_deleted` on commits |
| 4 | `entity/FunctionEntity.java` | 2 | JPA entity for parsed functions |
| 5 | `repository/FunctionEntityRepository.java` | 2 | JPA repository for function_entities |
| 6 | `service/TreeSitterParserService.java` | 2 | Tree-sitter AST parsing orchestrator |
| 7 | `context/service/ContextBuilderService.java` | 4 | Main orchestrator with CompletableFuture |
| 8 | `context/service/CommitFtsSearchService.java` | 4 | Thread 1: tsvector FTS search |
| 9 | `context/service/CommitPathSearchService.java` | 4 | Thread 2: File path search |
| 10 | `context/service/JGitPickaxeService.java` | 4 | Thread 3: JGit content search |
| 11 | `context/service/ContextScoringService.java` | 4 | Scoring + cut-off logic |
| 12 | `context/dto/ContextQuery.java` | 4 | Input DTO for context requests |
| 13 | `context/dto/ContextResult.java` | 4 | Output DTO with scored commits/PRs |
| 14 | `context/dto/ScoredCommit.java` | 4 | Commit with score breakdown |
| 15 | `context/controller/ContextController.java` | 4 | `POST /api/context/build` endpoint |
| 16 | `context/service/JitFetcherService.java` | 5 | JIT file fetcher with guardrails |

---

## Existing Files Modification Summary

| # | File | Changes |
|---|------|---------|
| 1 | [CommitFileChange.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitFileChange.java) | Remove `diffContent` and `diffComputed` fields |
| 2 | [Commit.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Commit.java) | Add `linesAdded`/`linesDeleted` aggregate fields |
| 3 | [GitIngestionService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java) | Compute linesAdded/linesDeleted inline (replace `0` stubs) |
| 4 | [RepositoryService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java) | Add HEAD-first AST parse call after ingestion; remove [DiffBackfillJob](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java#27-136) trigger |
| 5 | [CommitRepository.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/repository/CommitRepository.java) | Add native query methods for FTS and path-based search |
| 6 | [CommitFileChangeRepository.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/repository/CommitFileChangeRepository.java) | Remove `findByDiffComputedFalse*` methods |
| 7 | [pom.xml](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/pom.xml) | Add Tree-sitter dependency (JNI bindings or process wrapper) |
| 8 | [application.yml](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/application.yml) | Add context-builder thread pool config, tree-sitter path |

## Files to Delete

| # | File | Reason |
|---|------|--------|
| 1 | [DiffBackfillJob.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java) | Replaced by inline computation in Lightweight Sweep |
| 2 | [V6__add_diff_computed_flag.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V6__add_diff_computed_flag.sql) | Can't delete (Flyway history), but column is dropped in V7 |

---

## Implementation Priority Order

> [!TIP]
> Follow this order to maintain a working system at each step.

1. **V7 Migration** — Add tsvector/GIN, drop diff_content (Module 1)
2. **V9 Migration** — Add `lines_added`/`lines_deleted` to commits table
3. **Fix [GitIngestionService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java#36-330)** — Compute line counts inline (Module 2 Step 2)
4. **Remove [DiffBackfillJob](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java#27-136)** — Clean up dead code
5. **V8 Migration + FunctionEntity** — Add function_entities table (Module 2 Step 3)
6. **TreeSitterParserService** — Implement HEAD-first AST parse
7. **Context Builder** — Full Module 4 implementation (the brain)
8. **JitFetcherService** — Module 5 with guardrails
9. **Integration testing** — End-to-end context building + JIT fetch

> [!CAUTION]
> The V7 migration **drops the `diff_content` column**. Ensure all code referencing `CommitFileChange.diffContent` is updated **before** running this migration. The Flyway `validate-on-migrate: false` setting in [application.yml](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/application.yml) provides some safety, but the JPA entity must match the schema.
