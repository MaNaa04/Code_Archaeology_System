# Code Archaeology System — Database Structure Deep Dive
> **Purpose:** Interview preparation guide. Every table, column, constraint, index, trigger, sequence, and design decision explained with *why* context.

---

## 1. Technology Stack (Database Layer)

| Layer | Technology | Why |
|---|---|---|
| **Database** | PostgreSQL 15+ | Native `tsvector` / GIN for Full-Text Search; robust JSONB if needed later |
| **Migration Tool** | Flyway | Versioned, repeatable, auditable schema evolution (V1 → V12) |
| **ORM** | Hibernate / Spring Data JPA | Batch inserts (size 500), lazy loading, JPQL queries |
| **Connection Pool** | HikariCP | Pool size 5–25; `connection-timeout: 30s`, `idle-timeout: 600s` |
| **Cache** | Redis | 1-hour TTL for commit classifications; avoids re-running NLP every request |
| **DDL Policy** | `ddl-auto: validate` | Hibernate **never** auto-modifies schema in prod; Flyway owns all DDL |

---

## 2. Complete Schema — All Tables

### 2.1 `repositories` — The Root Entity

> The anchor of the entire schema. Every other table cascades from here.

```sql
CREATE TABLE repositories (
    id                    BIGSERIAL PRIMARY KEY,
    url                   VARCHAR(500) UNIQUE NOT NULL,
    name                  VARCHAR(200) NOT NULL,
    clone_path            VARCHAR(500),
    status                VARCHAR(50) NOT NULL DEFAULT 'pending',
    total_commits         INTEGER DEFAULT 0,
    created_at            TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at            TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    last_analyzed_at      TIMESTAMP,
    last_accessed_at      TIMESTAMP,
    -- Added V4
    last_metadata_sync    TIMESTAMP,
    -- Added V5 (Enrichment pipeline tracking)
    enrichment_status     VARCHAR(50) DEFAULT 'PENDING',
    enrichment_started_at TIMESTAMP,
    enrichment_completed_at TIMESTAMP,
    pr_count              INTEGER DEFAULT 0,
    issue_count           INTEGER DEFAULT 0
);
```

**Column-by-Column Explanation:**

| Column | Type | Purpose / Interview Talking Point |
|---|---|---|
| `id` | `BIGSERIAL` | Surrogate PK. Uses custom sequence `repository_id_seq` (INCREMENT BY 1) for Hibernate batch compatibility |
| `url` | `VARCHAR(500) UNIQUE` | Business key. The GitHub URL is the natural identity of a repository |
| `clone_path` | `VARCHAR(500)` | Disk path where the bare `.git` clone lives (`~/.code-archaeology/repos-storage/<hash>`) |
| `status` | `VARCHAR(50)` | Lifecycle state: `pending` → `PROCESSING` → `COMPLETED` / `FAILED` / `UPDATING` |
| `total_commits` | `INTEGER` | Denormalized counter — avoids `COUNT(*)` on the `commits` table for every dashboard call |
| `last_analyzed_at` | `TIMESTAMP` | When the last full Git ingestion completed |
| `last_metadata_sync` | `TIMESTAMP` | Captured **before** each GitHub API fetch. On the next sync, we send `since=last_metadata_sync` to the GitHub API to fetch only **delta** (changed) PRs/Issues — avoiding full re-fetch |
| `enrichment_status` | `VARCHAR(50)` | Maps to `EnrichmentStatus` enum. A pipeline state machine (see Section 5) |
| `pr_count` / `issue_count` | `INTEGER` | Denormalized counts so the REST response doesn't need extra joins |

**JPA Entity:** [`Repository.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Repository.java)
- `@PrePersist` / `@PreUpdate` lifecycle hooks auto-set `created_at` and `updated_at`
- `enrichmentStatus` uses `@Enumerated(EnumType.STRING)` — stores readable string, not ordinal integer

---

### 2.2 `commits` — The Core Event Log

> Every Git commit across every repository. This is the most queried table.

```sql
CREATE TABLE commits (
    id               BIGSERIAL PRIMARY KEY,
    repository_id    BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    commit_hash      VARCHAR(40) NOT NULL,
    short_hash       VARCHAR(10) NOT NULL,
    author_name      VARCHAR(200),
    author_email     VARCHAR(200),
    committer_name   VARCHAR(200),
    committer_email  VARCHAR(200),
    commit_message   TEXT,
    commit_date      TIMESTAMP NOT NULL,
    parent_hashes    TEXT,
    branch_name      VARCHAR(200),
    classification   VARCHAR(50) NOT NULL DEFAULT 'UNKNOWN',
    complexity_score INTEGER,
    created_at       TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    -- Added V8
    search_vector    tsvector,
    -- Added V9
    lines_added      INTEGER DEFAULT 0,
    lines_deleted    INTEGER DEFAULT 0,
    UNIQUE(repository_id, commit_hash)
);
```

**Column-by-Column Explanation:**

| Column | Type | Purpose / Interview Talking Point |
|---|---|---|
| `commit_hash` | `VARCHAR(40)` | Full 40-char SHA1 from Git |
| `short_hash` | `VARCHAR(10)` | First 7-10 chars. Used in URL-friendly display and fast human lookups |
| `author_*` vs `committer_*` | Separate columns | Author = who wrote the code. Committer = who applied it (e.g., a bot merging a PR). These differ in rebased/squash-merged commits |
| `parent_hashes` | `TEXT` | Space-separated list of parent commit SHAs. Merge commits have 2+ parents |
| `classification` | `VARCHAR(50)` | Result of `CommitClassificationService`. Maps to `CommitType` enum: `FEATURE`, `BUGFIX`, `REFACTOR`, `DOCS`, `TEST`, `CHORE`, `UNKNOWN` |
| `complexity_score` | `INTEGER` | Heuristic score: number of files changed × change magnitude |
| `lines_added` / `lines_deleted` | `INTEGER` | **Aggregate churn at commit level** (V9). Denormalized from `commit_file_changes` for fast Impact Score calculations without joining the changes table |
| `search_vector` | `tsvector` | **PostgreSQL Full-Text Search column** (V8). Auto-populated by a DB trigger on every INSERT/UPDATE. Enables sub-5ms FTS queries |

**Unique Constraint:** `UNIQUE(repository_id, commit_hash)` — the same commit SHA can exist across different repositories (forks), but must be unique within one repo.

**JPA Entity:** [`Commit.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Commit.java)
- `@ManyToOne(fetch = FetchType.LAZY)` on `repository` — avoids loading the full repository object on every commit query
- `classification` stored as `@Enumerated(EnumType.STRING)`

---

### 2.3 `files` — File Identity Registry

> A canonical registry of every unique file path seen in a repository.

```sql
CREATE TABLE files (
    id             BIGSERIAL PRIMARY KEY,
    repository_id  BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    file_path      VARCHAR(1000) NOT NULL,
    status         VARCHAR(20) NOT NULL DEFAULT 'active',
    first_commit_id BIGINT,
    last_commit_id  BIGINT,
    created_at     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(repository_id, file_path)
);
```

**Key Design Decisions:**

| Concept | Explanation |
|---|---|
| **Why a separate `files` table?** | Normalizes file paths. Without it, `commit_file_changes` would store the full path string in every row, causing massive duplication for hot files (e.g., a file changed 500 times = 500 copies of the same path string) |
| `status` column | Tracks if a file is `active` (still exists in HEAD) or `deleted` |
| `first_commit_id` / `last_commit_id` | Soft pointers to lifecycle events. Not FK-constrained to allow for flexibility during batch ingestion |
| Unique on `(repository_id, file_path)` | The same path can exist in different repos. Within one repo, each path is unique |

**JPA Entity:** [`FileEntity.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/FileEntity.java)
- Note: `repository_id` is stored as a raw `Long` column (not a JPA `@ManyToOne`) — this is intentional for the batch ingestion path to avoid lazy-load overhead

---

### 2.4 `commit_file_changes` — The Diff Log

> Records exactly which file changed in which commit, and by how much.

```sql
CREATE TABLE commit_file_changes (
    id           BIGSERIAL PRIMARY KEY,
    commit_id    BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    file_id      BIGINT NOT NULL REFERENCES files(id) ON DELETE CASCADE,
    change_type  VARCHAR(20) NOT NULL,  -- ADD, MODIFY, DELETE, RENAME, COPY
    old_path     VARCHAR(1000),
    new_path     VARCHAR(1000),
    lines_added  INTEGER DEFAULT 0,
    lines_deleted INTEGER DEFAULT 0,
    created_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
```

**Column-by-Column Explanation:**

| Column | Purpose |
|---|---|
| `change_type` | Git diff status letter: `ADD` (new file), `MODIFY` (changed), `DELETE` (removed), `RENAME` (path moved), `COPY` (duplicated) |
| `old_path` / `new_path` | Both populated for RENAME operations. For non-renames, `new_path` is the canonical path |
| `lines_added` / `lines_deleted` | **Per-file, per-commit line counts.** Used to compute hotspot scores and the commit-level aggregates in `commits.lines_added` |

**What was removed (V8 — Storage Philosophy Upgrade):**

| Removed Column | Why |
|---|---|
| `diff_content TEXT` | Anti-pattern: we were duplicating Git's data. Git is the source of truth for diff content. Postgres became a "diff storage" which wasted hundreds of GBs. Removed; diffs are now generated **on-demand** via JGit |
| `diff_computed BOOLEAN` | No longer needed after removing `diff_content` |

> **Interview Point:** "We started storing raw diff text in Postgres, which turned out to be a classic premature optimization anti-pattern. A single large repo caused the database to balloon by gigabytes. We pivoted to a 'metadata-only index' philosophy — Postgres stores *what* changed and *how much*, and Git stores the actual code. On-demand diff generation (JIT) is fast enough (<100ms) for our use case."

**JPA Entity:** [`CommitFileChange.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitFileChange.java)

---

### 2.5 `pull_requests` — GitHub PR Data

> Stores Pull Request metadata fetched from the GitHub API.

```sql
CREATE TABLE pull_requests (
    pr_id         BIGINT PRIMARY KEY,  -- GitHub's own PR number (natural key)
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    title         TEXT,
    body          TEXT,
    state         VARCHAR(50),         -- OPEN, CLOSED, MERGED
    created_at    TIMESTAMP WITH TIME ZONE,
    merged_at     TIMESTAMP WITH TIME ZONE,
    -- Added V8
    search_vector tsvector
);
```

**Key Design Decision — Natural vs Surrogate PK:**

> `pr_id` is GitHub's own PR number (e.g., PR #1234 on GitHub). This is **intentionally used as the primary key** because:
> 1. GitHub PR numbers are stable and globally unique within a repo
> 2. Using them as PKs makes linking trivial — no need to look up a surrogate ID
> 3. The join table `commit_pull_requests` references `pr_id` directly

**JPA Trick — `Persistable<Long>`:**
The `PullRequest` entity implements `Persistable<Long>` and overrides `isNew()` to always return `true`. This forces Hibernate to skip its `SELECT ... WHERE id = ?` existence check and go straight to `INSERT`. Without this, Hibernate would issue one SELECT per PR before each INSERT, killing batch performance.

**JPA Entity:** [`PullRequest.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/entity/PullRequest.java)

---

### 2.6 `issues` — GitHub Issue Data

> Stores Issue metadata fetched from the GitHub API.

```sql
CREATE TABLE issues (
    id                  BIGSERIAL PRIMARY KEY,  -- Surrogate key
    github_issue_number BIGINT NOT NULL,        -- GitHub's issue number (repo-scoped)
    repository_id       BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    title               TEXT,
    body                TEXT,
    state               VARCHAR(50),            -- OPEN, CLOSED
    created_at          TIMESTAMP WITH TIME ZONE,
    -- Added V8
    search_vector       tsvector,
    CONSTRAINT uk_issues_repo_number UNIQUE (repository_id, github_issue_number)
);
```

**Key Design Decision — Why a Surrogate Key Here But Not for PRs?**

| Entity | PK Strategy | Reason |
|---|---|---|
| `pull_requests` | Natural key (`pr_id` = GitHub PR number) | GitHub PR numbers are unique per repo; safe to use as PK |
| `issues` | Surrogate key (`BIGSERIAL id`) + `github_issue_number` | Same logic could apply, BUT GitHub issue numbers are scoped to a repo. Two repos can both have issue #1. A surrogate key prevents accidental cross-repo collisions |

> **Interview Point:** "GitHub issue numbers are NOT globally unique. Issue #42 on `facebook/react` is completely different from issue #42 on `torvalds/linux`. We must always query issues using `(repository_id, github_issue_number)` together, never by issue number alone. The unique constraint `uk_issues_repo_number` enforces this at the database level."

**JPA Entity:** [`Issue.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/entity/Issue.java)

---

### 2.7 `commit_issues` — Many-to-Many Join (Commits ↔ Issues)

```sql
CREATE TABLE commit_issues (
    id         BIGSERIAL PRIMARY KEY,
    commit_id  BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    issue_id   BIGINT NOT NULL REFERENCES issues(id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (commit_id, issue_id)
);
```

**Why this exists:** A single commit can close multiple issues (`closes #1, fixes #2`). A single issue can be referenced by multiple commits across a feature branch. This is a classic M:N relationship requiring a join table.

**JPA Entity:** [`CommitIssue.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitIssue.java)
- Uses `allocationSize = 500` sequence for batch insert performance

---

### 2.8 `commit_pull_requests` — Many-to-Many Join (Commits ↔ PRs)

```sql
CREATE TABLE commit_pull_requests (
    id         BIGSERIAL PRIMARY KEY,
    commit_id  BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    pr_id      BIGINT NOT NULL REFERENCES pull_requests(pr_id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (commit_id, pr_id)
);
```

**Why M:N (not 1:N)?**
- A PR can contain many commits (feature branch → squash → merge)
- A commit can appear in multiple PRs (cherry-picked hotfix, backport PRs)

**JPA Entity:** [`CommitPullRequest.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitPullRequest.java)

---

### 2.9 `function_entities` — Function Identity Registry

> Tracks every unique function/method discovered via AST parsing.

```sql
CREATE TABLE function_entities (
    id            BIGSERIAL PRIMARY KEY,
    repository_id BIGINT NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    file_id       BIGINT REFERENCES files(id) ON DELETE CASCADE,  -- Nullable (V10)
    file_path     VARCHAR(1000),   -- Added V10 (replaces file_id in unique constraint)
    name          VARCHAR(512) NOT NULL,
    signature     TEXT NOT NULL,
    language      VARCHAR(50) NOT NULL,  -- JAVA, PYTHON, JS, TS, GO, C, CPP, CSHARP, RUBY, PHP
    start_line    INTEGER,        -- Added V10
    end_line      INTEGER,        -- Added V10
    commit_hash   VARCHAR(40),    -- Added V10 (which HEAD commit was parsed)
    created_at    TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_function_identity UNIQUE (repository_id, file_path, signature)
);
```

**Evolution Story (V7 → V10):**

| Version | Change | Reason |
|---|---|---|
| V7 | Created with `UNIQUE (repository_id, file_id, signature)` | Initial design: identify functions by file entity + signature |
| V10 | Made `file_id` nullable; added `file_path`; changed unique to `(repository_id, file_path, signature)` | HEAD-first parse runs before file entities are created, so `file_id` is not always available. `file_path` is always known from the AST parser |

**What `signature` means:** A function's full signature string, e.g., `public String findByEmail(String email)`. Two overloaded methods will have different signatures and thus different rows.

---

### 2.10 `commit_function_changes` — Function-Level Change Events

> Tracks how individual functions changed across commits (from AST diff).

```sql
CREATE TABLE commit_function_changes (
    id                  BIGSERIAL PRIMARY KEY,
    commit_id           BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    function_id         BIGINT NOT NULL REFERENCES function_entities(id) ON DELETE CASCADE,
    change_type         VARCHAR(50) NOT NULL,  -- ADDED, MODIFIED, DELETED, RENAMED
    start_line          INT,
    end_line            INT,
    cyclomatic_complexity INT,
    created_at          TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
```

> This table enables answering: *"Which functions changed most frequently?"* or *"What was the cyclomatic complexity of `processPayment()` at commit X?"*

**Migration Source:** [V7__create_function_tracking_tables.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V7__create_function_tracking_tables.sql)

---

## 3. Complete Entity Relationship Diagram

```
repositories (1)
    │
    ├──────────────────── (N) commits
    │                              │
    │                              ├── (N) commit_file_changes ── (N) files
    │                              │
    │                              ├── (N) commit_issues ─────── (N) issues
    │                              │
    │                              └── (N) commit_pull_requests ─ (N) pull_requests
    │
    ├──────────────────── (N) files
    │
    ├──────────────────── (N) issues
    │
    ├──────────────────── (N) pull_requests
    │
    └──────────────────── (N) function_entities
                                    │
                                    └── (N) commit_function_changes
                                              │
                                              └── references commits(id)
```

**Cardinality Summary:**

| Relationship | Type | Join Strategy |
|---|---|---|
| Repository → Commits | 1:N | FK `repository_id` on `commits` |
| Repository → Files | 1:N | FK `repository_id` on `files` |
| Repository → Issues | 1:N | FK `repository_id` on `issues` |
| Repository → Pull Requests | 1:N | FK `repository_id` on `pull_requests` |
| Repository → Function Entities | 1:N | FK `repository_id` on `function_entities` |
| Commits ↔ Files | M:N (through diff) | `commit_file_changes` join table |
| Commits ↔ Issues | M:N | `commit_issues` join table |
| Commits ↔ Pull Requests | M:N | `commit_pull_requests` join table |
| Function Entities → Commit Changes | 1:N | FK `function_id` on `commit_function_changes` |

---

## 4. Indexes — Full Catalog

### Core Performance Indexes

```sql
-- commits table
CREATE INDEX idx_commits_repo_id ON commits(repository_id);
CREATE INDEX idx_commit_hash ON commits(commit_hash);
CREATE INDEX idx_commit_date ON commits(commit_date);
CREATE INDEX idx_commits_classification ON commits(classification);
CREATE INDEX idx_commits_repo_classification ON commits(repository_id, classification);
CREATE INDEX idx_commits_churn ON commits(repository_id, lines_added, lines_deleted);

-- files table
CREATE INDEX idx_files_repo_id ON files(repository_id);

-- commit_file_changes table
CREATE INDEX idx_commit_file_changes_commit ON commit_file_changes(commit_id);
CREATE INDEX idx_commit_file_changes_file ON commit_file_changes(file_id);
CREATE INDEX idx_file_changes_path_commit ON commit_file_changes(commit_id, new_path);  -- V8 composite

-- pull_requests / issues
CREATE INDEX idx_pr_repository_id ON pull_requests(repository_id);
CREATE INDEX idx_issue_repository_id ON issues(repository_id);

-- commit link tables
CREATE INDEX idx_commit_issues_commit_id ON commit_issues(commit_id);
CREATE INDEX idx_commit_issues_issue_id ON commit_issues(issue_id);
CREATE INDEX idx_commit_pull_requests_commit_id ON commit_pull_requests(commit_id);
CREATE INDEX idx_commit_pull_requests_pr_id ON commit_pull_requests(pr_id);

-- function_entities
CREATE INDEX idx_function_entities_repo ON function_entities(repository_id);
CREATE INDEX idx_function_entities_file ON function_entities(file_id);
CREATE INDEX idx_func_entity_path ON function_entities(repository_id, file_path);
CREATE INDEX idx_func_entity_name ON function_entities(name);

-- commit_function_changes
CREATE INDEX idx_commit_function_changes_commit ON commit_function_changes(commit_id);
CREATE INDEX idx_commit_function_changes_function ON commit_function_changes(function_id);
```

### Full-Text Search (GIN) Indexes

```sql
-- GIN indexes for sub-5ms FTS queries (V8)
CREATE INDEX idx_commits_fts ON commits USING GIN (search_vector);
CREATE INDEX idx_prs_fts ON pull_requests USING GIN (search_vector);
CREATE INDEX idx_issues_fts ON issues USING GIN (search_vector);
```

**Why GIN over B-Tree for FTS?**
- `tsvector` is a complex type (a sorted list of lexemes + positions)
- B-Tree indexes work on totally ordered scalar types — they cannot index `tsvector` efficiently
- GIN (Generalized Inverted Index) inverts the lexeme → row mapping, enabling O(log N) lookup for any keyword
- A `@@` operator query (`search_vector @@ to_tsquery('english', 'payment')`) uses the GIN index and typically runs in **< 5ms** even on millions of rows

---

## 5. DB Triggers (Auto-maintained FTS Vectors)

> These triggers eliminate the need for application-level FTS maintenance. Every INSERT or UPDATE automatically recalculates the `search_vector`.

### Commits Trigger

```sql
CREATE OR REPLACE FUNCTION update_commit_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector := to_tsvector('english', COALESCE(NEW.commit_message, ''));
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_commit_search_vector
    BEFORE INSERT OR UPDATE ON commits
    FOR EACH ROW EXECUTE FUNCTION update_commit_search_vector();
```

### Pull Requests Trigger (Weighted FTS)

```sql
CREATE OR REPLACE FUNCTION update_pr_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector :=
        setweight(to_tsvector('english', COALESCE(NEW.title, '')), 'A') ||
        setweight(to_tsvector('english', COALESCE(NEW.body,  '')), 'B');
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
```

### Issues Trigger (Weighted FTS)

```sql
CREATE OR REPLACE FUNCTION update_issue_search_vector() RETURNS trigger AS $$
BEGIN
    NEW.search_vector :=
        setweight(to_tsvector('english', COALESCE(NEW.title, '')), 'A') ||
        setweight(to_tsvector('english', COALESCE(NEW.body,  '')), 'B');
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
```

**Weight Explanation (`setweight`):**
- `'A'` = highest weight (title matches rank higher than body matches)
- `'B'` = second weight (body text)
- PostgreSQL FTS ranking functions (`ts_rank`) use these weights to order results

**COALESCE Usage:** Wrapping fields in `COALESCE(field, '')` prevents `to_tsvector` from returning NULL when the field is empty.

---

## 6. Sequences — Hibernate Batch Insert Optimization

> Standard `BIGSERIAL` (which uses `GENERATED BY DEFAULT AS IDENTITY`) uses the `IDENTITY` strategy in Hibernate, which **breaks batch inserts**. IDENTITY requires Hibernate to execute an INSERT and then fetch the generated ID before it can buffer the next row. This creates a 1-row-at-a-time bottleneck.

**Solution: Explicit SEQUENCE with `allocationSize = 500`**

```sql
-- V11: Custom sequences for bulk entities
CREATE SEQUENCE commit_id_seq             INCREMENT BY 500 START WITH 1;
CREATE SEQUENCE commit_file_change_id_seq INCREMENT BY 500 START WITH 1;
CREATE SEQUENCE commit_issue_id_seq       INCREMENT BY 500 START WITH 1;
CREATE SEQUENCE commit_pr_id_seq          INCREMENT BY 500 START WITH 1;
CREATE SEQUENCE issue_id_seq              INCREMENT BY 500 START WITH 1;
CREATE SEQUENCE function_entity_id_seq    INCREMENT BY 500 START WITH 1;
CREATE SEQUENCE file_entity_id_seq        INCREMENT BY 500 START WITH 1;
CREATE SEQUENCE repository_id_seq         INCREMENT BY 1   START WITH 1;  -- V12 fixed back to 1
```

**How `allocationSize = 500` works:**
1. Hibernate fetches one sequence value from the DB (e.g., `nextval = 1000`)
2. It allocates IDs `1000` through `1499` **in memory** without any DB round-trips
3. 500 entities can be ID'd and batched in a single `INSERT` statement
4. Only one DB sequence call per 500 rows = **500x reduction** in sequence round-trips

**JPA Annotation (example for Commit):**
```java
@GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "commit_seq")
@SequenceGenerator(name = "commit_seq", sequenceName = "commit_id_seq", allocationSize = 500)
```

> `repository_id_seq` uses `allocationSize = 1` (V12 fix) because repositories are rare, singleton insertions — using 500 would waste sequence values.

---

## 7. Enrichment Status State Machine

The `enrichment_status` column on `repositories` tracks a pipeline with these states:

```
PENDING
  │
  ▼
FETCHING_PRS          ← GitHub API: fetching pull requests
  │
  ▼
FETCHING_ISSUES       ← GitHub API: fetching issues
  │
  ▼
LINKING               ← Linking commits ↔ PRs and commits ↔ Issues
  │
  ├──► COMPLETED      ← All steps succeeded
  ├──► PARTIAL        ← Some data missing (API timeout/504)
  └──► FAILED         ← Catastrophic failure
```

**How `last_metadata_sync` enables delta enrichment:**
1. Before each enrichment run, we record `NOW()` into `last_metadata_sync`
2. GitHub API call: `GET /repos/{owner}/{repo}/pulls?since={last_metadata_sync}`
3. Only changed/new PRs are returned — avoids fetching thousands of unchanged PRs
4. Next sync captures a new timestamp before fetching

---

## 8. Full-Text Search Architecture

### How FTS is Used in Practice

The `ContextBuilderService` runs three search threads in parallel:

| Thread | Strategy | DB Operation |
|---|---|---|
| Thread 1 | **FTS Search** | `SELECT * FROM commits WHERE search_vector @@ to_tsquery('english', ?)` |
| Thread 2 | **Path Search** | `SELECT * FROM commit_file_changes WHERE new_path LIKE ?` |
| Thread 3 | **JGit Pickaxe** | Git CLI search (not DB) — searches actual code content |

### Sample FTS Query Flow

```sql
-- Finding commits related to "payment processing"
SELECT c.id, c.commit_hash, c.commit_message,
       ts_rank(c.search_vector, query) AS rank
FROM commits c,
     to_tsquery('english', 'payment & processing') query
WHERE c.repository_id = 42
  AND c.search_vector @@ query
ORDER BY rank DESC
LIMIT 10;
```

**`to_tsquery` vs `plainto_tsquery`:**
- `to_tsquery('english', 'payment & processing')` — requires explicit operators (`&`, `|`, `!`)
- `plainto_tsquery('english', 'payment processing')` — converts plain text, implicitly ANDs terms
- We use `to_tsquery` for precise control over the query structure

---

## 9. Migration Timeline (V1 → V12)

| Version | File | What Changed | Why |
|---|---|---|---|
| V1 | `create_core_tables.sql` | `repositories`, `commits`, `files`, `commit_file_changes` | Foundation — all Git ingestion data |
| V2 | `create_analysis_tables.sql` | `pull_requests`, `issues` | GitHub enrichment data |
| V3 | `create_commit_linking_tables.sql` | `commit_issues`, `commit_pull_requests` | M:N linking between commits and GitHub data |
| V4 | `add_last_metadata_sync.sql` | `repositories.last_metadata_sync` | Enables delta (incremental) GitHub syncs |
| V5 | `add_enrichment_tracking.sql` | `enrichment_status`, `*_at` columns, `pr_count`, `issue_count` | Pipeline state tracking without polling multiple tables |
| V6 | `add_diff_computed_flag.sql` | `commit_file_changes.diff_computed` | **Deprecated in V8** — tracking which rows had diffs computed |
| V7 | `create_function_tracking_tables.sql` | `function_entities`, `commit_function_changes` | AST-level function tracking |
| V8 | `storage_philosophy_upgrade.sql` | Dropped `diff_content`/`diff_computed`; added `tsvector` + GIN indexes + triggers | **Major pivot:** Git is truth for content; Postgres is metadata-only index |
| V9 | `add_commit_line_counts.sql` | `commits.lines_added`, `commits.lines_deleted` | Fast aggregate churn without joining to `commit_file_changes` |
| V10 | `enhance_function_entities.sql` | Made `file_id` nullable; added `file_path`, `start_line`, `end_line`, `commit_hash` | Supports HEAD-first AST parse before file entities exist |
| V11 | `add_sequences_for_hibernate_batching.sql` | Custom `SEQUENCE` objects for all bulk tables | Unlocks Hibernate batch inserts (size 500) |
| V12 | `fix_repository_id_seq_increment.sql` | `ALTER SEQUENCE repository_id_seq INCREMENT BY 1` | Fixes `repository_id_seq` over-incrementing (repositories are rare, not bulk) |

---

## 10. Key Design Principles & Interview Discussion Points

### 10.1 Storage Philosophy — "Git is the Source of Truth"
> We initially stored raw `diff_content` (the actual code diff text) in Postgres. This caused:
> - **Storage explosion**: A large monorepo added gigabytes to the DB
> - **Redundancy**: Git already stores every diff perfectly
>
> **Resolution (V8):** Dropped `diff_content`. All code content is fetched on-demand from the bare Git clone using JGit. Postgres stores only metadata (what changed, how much, who, when).

### 10.2 Cascade Delete Strategy
> All child tables use `ON DELETE CASCADE` from `repositories`. Deleting one repository row removes all commits, files, diffs, PRs, issues, and functions automatically — no orphaned data.

### 10.3 Denormalization for Performance
> Several columns are intentionally denormalized:
> - `repositories.total_commits` — avoids COUNT(*) query on every API call
> - `repositories.pr_count` / `issue_count` — same pattern
> - `commits.lines_added` / `lines_deleted` — aggregate of per-file changes, pre-computed for fast impact scoring

### 10.4 Hibernate IDENTITY Trap (V11)
> Hibernate's `IDENTITY` generation strategy issues a DB round-trip per row for the generated key. With 50,000+ commits per repo, this was catastrophically slow. Custom `SEQUENCE` + `allocationSize = 500` reduced 50,000 DB round-trips to 100.

### 10.5 The `Persistable<Long>` Trick for PRs
> Since `pull_requests.pr_id` is a natural key (not a DB-generated sequence), Hibernate cannot tell if a row is "new" or not. By default, it issues a `SELECT` before each `INSERT` to check existence — again killing batch performance.
>
> `PullRequest implements Persistable<Long>` with `isNew() { return true; }` tells Hibernate to **always assume the row is new** and go straight to `INSERT`. The unique constraint on `pr_id` handles any actual duplicates at the DB level.

### 10.6 GitHub Issue Number Scoping
> GitHub issue numbers are **repository-scoped**, not globally unique. The unique constraint `UNIQUE(repository_id, github_issue_number)` enforces this business rule. Queries must always include `repository_id` — this is enforced in the `IssueRepository.findByRepository_IdAndIssueId()` method.

### 10.7 HikariCP Connection Pool Configuration
```yaml
hikari:
  maximum-pool-size: 25      # Cap at 25 to avoid exhausting Postgres max_connections
  minimum-idle: 5            # Keep 5 warm connections always ready
  connection-timeout: 30000  # 30s before giving up on getting a connection
  idle-timeout: 600000       # Evict idle connections after 10 minutes
```

---

## 11. Common Interview Questions & Answers

**Q: Why PostgreSQL over MySQL for this system?**
> PostgreSQL's native `tsvector` + `GIN` indexes and `to_tsvector` / `to_tsquery` functions provide production-grade full-text search without a separate Elasticsearch cluster. The `@@` operator and `ts_rank` function give us weighted relevance scoring out of the box.

**Q: How do you handle the same commit appearing in multiple branches?**
> The unique constraint is `UNIQUE(repository_id, commit_hash)`. A commit SHA is unique within a repository regardless of which branch it's on. Branch name is stored as a metadata field, not part of the identity.

**Q: Why not use a graph database for commit relationships?**
> The `parent_hashes` column stores parent SHA references as a text field. For our use case (commit history, PR linking), the relational model with indexes is sufficient. A graph DB would be warranted if we needed to traverse arbitrary commit chains (e.g., "all commits reachable from this tag") — which is better served by JGit directly.

**Q: What happens if two processes try to insert the same commit simultaneously?**
> The `UNIQUE(repository_id, commit_hash)` constraint is a database-level guard. JPA/Hibernate will throw a `DataIntegrityViolationException` on duplicate insert. The ingestion service handles this with upsert-style logic — checking existence before insert during incremental refresh.

**Q: How does FTS ranking work for search results?**
> `ts_rank(search_vector, query)` returns a float score based on:
> - Term frequency in the document
> - Weight of the matched field (`A` = title, `B` = body)
> - Document length normalization (optional)
> Results are `ORDER BY rank DESC` so most relevant commits appear first.

**Q: Why store `lines_added` at both commit level and file-change level?**
> The `commit_file_changes` table has per-file counts for granular hotspot analysis. The `commits` table has aggregate totals for fast commit-level impact scoring. Computing the aggregate from child rows on every request would require a join and GROUP BY — too slow for high-frequency API calls.

**Q: What is cyclomatic complexity and how is it stored?**
> Cyclomatic complexity measures the number of independent paths through a function (branches + 1). It's stored in `commit_function_changes.cyclomatic_complexity` — recorded at the time of each function change, so we can track how a function's complexity evolved over its commit history.
