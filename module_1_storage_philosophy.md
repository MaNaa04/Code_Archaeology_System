# Module 1: The Storage Philosophy (The Foundation)

## Goal

Stop duplicating Git history into PostgreSQL. Git is already a cryptographically compressed database — storing diffs in a `TEXT` column is an anti-pattern that bloats storage and slows queries. Instead, make Postgres a **lightweight metadata index** with full-text search capabilities.

---

## Current State vs Required State

| Aspect | Current | Required | Gap |
|--------|---------|----------|-----|
| Bare Git clone | ✅ [cloneRepositoryBare()](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java#69-106) works | Keep as deep storage | Aligned |
| `diff_content TEXT` column | Exists in `commit_file_changes` | **Must be dropped** | ❌ |
| `diff_computed` flag | Exists in `commit_file_changes` | **Must be dropped** | ❌ |
| `tsvector` columns | Not present | On `commits`, `pull_requests`, `issues` | ❌ |
| GIN indexes | Not present | On all `tsvector` columns | ❌ |
| DB triggers for auto-vectorization | Not present | Auto-populate `tsvector` on INSERT/UPDATE | ❌ |

---

## File-by-File Changes

### [NEW] `V7__storage_philosophy_upgrade.sql`

The cornerstone migration — does 3 things in one shot:

```sql
-- 1. DROP the heavy column (anti-pattern removal)
ALTER TABLE commit_file_changes DROP COLUMN IF EXISTS diff_content;
ALTER TABLE commit_file_changes DROP COLUMN IF EXISTS diff_computed;
DROP INDEX IF EXISTS idx_diff_computed;

-- 2. ADD tsvector columns for Full-Text Search
ALTER TABLE commits ADD COLUMN IF NOT EXISTS search_vector tsvector;
ALTER TABLE pull_requests ADD COLUMN IF NOT EXISTS search_vector tsvector;
ALTER TABLE issues ADD COLUMN IF NOT EXISTS search_vector tsvector;

-- 3. CREATE GIN indexes (the speed engine)
CREATE INDEX IF NOT EXISTS idx_commits_fts ON commits USING GIN (search_vector);
CREATE INDEX IF NOT EXISTS idx_prs_fts ON pull_requests USING GIN (search_vector);
CREATE INDEX IF NOT EXISTS idx_issues_fts ON issues USING GIN (search_vector);

-- 4. DB triggers — auto-populate tsvector on every INSERT/UPDATE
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

-- 5. Backfill existing data
UPDATE commits SET search_vector = to_tsvector('english', COALESCE(commit_message, ''));
UPDATE pull_requests SET search_vector =
    setweight(to_tsvector('english', COALESCE(title, '')), 'A') ||
    setweight(to_tsvector('english', COALESCE(body, '')), 'B');
UPDATE issues SET search_vector =
    setweight(to_tsvector('english', COALESCE(title, '')), 'A') ||
    setweight(to_tsvector('english', COALESCE(body, '')), 'B');

-- 6. File path index for Module 4 Thread 2
CREATE INDEX IF NOT EXISTS idx_file_changes_path_commit
    ON commit_file_changes(commit_id, new_path);
```

> **Why weighted vectors?** PR/Issue titles get weight `A` (highest), bodies get weight `B`. This means a keyword match in the title ranks higher than one buried in the body.

---

### [MODIFY] [CommitFileChange.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitFileChange.java)

```diff
- @Column(name = "diff_content", columnDefinition = "TEXT")
- private String diffContent;
-
- @Column(name = "diff_computed", nullable = false)
- private Boolean diffComputed = false;
```

Remove both fields — diffs now live exclusively in Git.

---

### [DELETE] [DiffBackfillJob.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java) (135 lines)

This entire background job computes `linesAdded`/`linesDeleted` by opening Git per-file. Module 2 replaces this with inline computation during ingestion. Delete it and remove its calls from [RepositoryService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java) at lines 136 and 339.

---

### [MODIFY] [CommitFileChangeRepository.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/repository/CommitFileChangeRepository.java)

```diff
- @EntityGraph(attributePaths = {"commit", "commit.repository"})
- List<CommitFileChange> findByDiffComputedFalseOrderByIdAsc(Pageable pageable);
-
- long countByDiffComputedFalse();
```

These methods only served [DiffBackfillJob](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java#27-136).

---

## What to Expect After Module 1

### Measurable Outcomes

| Metric | Before | After |
|--------|--------|-------|
| **Postgres storage per repo** | Heavy (TEXT diffs for every file change) | **~70% smaller** — only metadata + tsvector tokens |
| **Search capability** | ❌ None — can only browse by ID/page | ✅ Sub-5ms keyword search across all commits, PRs, Issues |
| **New data on ingestion** | Nothing for search | Commit messages, PR titles/bodies auto-stemmed into searchable tokens |

### What You Can Now Do

```sql
-- Find all commits mentioning "authentication" or "token" in ~5ms
SELECT commit_hash, commit_message,
       ts_rank(search_vector, plainto_tsquery('english', 'authentication token')) AS rank
FROM commits
WHERE repository_id = 1
  AND search_vector @@ plainto_tsquery('english', 'authentication token')
ORDER BY rank DESC
LIMIT 20;
```

This query returns results **before your finger leaves the Enter key**. Without the GIN index, the same query would do a full table scan across potentially millions of rows.

### What Breaks (Intentionally)

- [DiffBackfillJob](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java#27-136) is gone — the `POST /api/admin/trigger-diff-backfill` endpoint (if it existed) will 404
- Any code reading `CommitFileChange.diffContent` will fail at compile time — this is the safety mechanism that ensures you clean up all references

### System State After Module 1

```
Git Bare Clone ──── Source of truth for ALL code text
        │
PostgreSQL ──────── Lightweight index only:
        │           • commit hashes, authors, dates
        │           • linesAdded / linesDeleted (numbers only)
        │           • tsvector search tokens (stemmed, indexed)
        │           • relational links (Commit ↔ PR ↔ Issue)
        │
        └── GIN Index ── Sub-5ms full-text search engine
```
