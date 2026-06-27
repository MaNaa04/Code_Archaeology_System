# Git History Ingestion Module — Complete Deep-Dive

> **Who this is for:** You've already understood Module 1 (Repository Management). You know basic Java, REST APIs, and Spring Boot. But you've never touched Git internals, JGit, or large-scale data pipelines before. This document covers everything — from scratch, with analogies.

---

## How This Module Connects to Module 1 (Repository Management)

Before diving into anything technical, let's establish the **handoff point** between the two modules — because this is crucial to understanding why the ingestion module exists at all.

### The Bridge: `RepositoryService.analyzeRepository()`

Module 1 and Module 2 are **not two separate systems.** They are orchestrated by a single method in [`RepositoryService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java). Here's the exact sequence:

```
POST /api/repositories/analyze (HTTP request arrives)
    │
    ▼
RepositoryController.java  (receives request)
    │
    ▼
RepositoryService.analyzeRepository(repoUrl)   ← THE BRIDGE METHOD
    │
    ├── [Module 1] Creates Repository record in PostgreSQL (status = PROCESSING)
    │
    ├── [Module 1] Saves clone path to the DB early:
    │       clonePath = gitIngestionService.getStoragePath(repoUrl)
    │       repo.setClonePath(clonePath)   ← DB updated here
    │
    └── [Module 2] Calls gitIngestionService.processRepository(repoUrl, repo.getId(), callback)
            │
            ├── Clones the repo to disk (bare clone)
            ├── Walks every commit
            ├── Saves commits → PostgreSQL
            ├── Saves file changes → PostgreSQL
            └── Fires callback → triggers AST parsing + GitHub Enrichment in parallel
```

**The key insight:** `RepositoryService` is Module 1's orchestrator, but it *calls into* `GitIngestionService` (Module 2) as its next step. There's no separate trigger, no message queue, no separate API call — it's a direct method call within the same async task. Module 1 creates the record, Module 2 fills it with history.

The `@Async("taskExecutor")` annotation on `analyzeRepository()` means the entire pipeline (both modules) runs in a background thread — that's why the REST API returns immediately with `202 ACCEPTED` while all the heavy lifting happens behind the scenes.

---

## 1. What Problem Does This Module Solve?

### What is Git history and why is it valuable?

Think of a Git repository like a **medical chart for code.** Every time a developer makes a change — adds a feature, fixes a bug, deletes old code — they create a **commit.** A commit is a snapshot of what the entire codebase looked like at that exact moment, along with metadata: *who* made the change, *when*, and a note about *why* (the commit message).

Over years, a project can accumulate thousands or even hundreds of thousands of these snapshots. That history is extraordinarily valuable:

- **Who broke what?** You can trace a bug to the exact commit that introduced it.
- **Why was this decision made?** The commit message explains the reasoning.
- **Which files are most volatile?** Files changed in 500 commits are "hot spots" — unstable, risky.
- **Who owns which part of the codebase?** The developer who touches `PaymentService.java` 200 times clearly owns that file.
- **When did the project change direction?** A spike in a certain file type at a certain date reveals a major architectural shift.

Without this history living in your own structured database, you'd have to ask the raw Git repository every single question — which is slow, inflexible, and impossible to query with SQL.

### What gap does this module fill?

After Module 1 runs, you have:
- ✅ A `Repository` row in PostgreSQL (with URL, name, status = PROCESSING)
- ✅ A bare Git clone on disk at `~/.code-archaeology/repos-storage/{hash}/`

What you **don't** have yet:
- ❌ Any commits in the database
- ❌ Any file records
- ❌ Any knowledge of who changed what, when, or how much

Git History Ingestion reads through every commit in the cloned repo and **translates raw Git history into structured, queryable PostgreSQL rows.** It fills three tables: `commits`, `files`, and `commit_file_changes`.

---

## 2. What is JGit and How Is It Used Here?

### JGit from scratch

JGit is a **pure Java implementation of Git.** It lets your Java program read and manipulate Git repositories the same way the `git` command-line tool does — but entirely within your JVM, with no external process spawning.

**Why not just call `git log` in a shell?**

You *could* do `Runtime.getRuntime().exec("git log ...")` and parse the output. Beginner projects often do this. But it's terrible for production systems:
1. **Speed:** Spawning a new OS process for every commit is orders of magnitude slower than calling a Java method.
2. **Parsing fragility:** You'd have to parse `git log`'s text output manually. One unusual commit message with a newline in it breaks your parser.
3. **Cross-platform nightmares:** Shell commands behave differently on Windows, Linux, and macOS.
4. **No programmatic access to Git objects:** JGit gives you direct access to Git's internal object model (trees, blobs, commits, diffs) as Java objects.

JGit, by contrast, is battle-tested, runs in-process, and is what tools like Eclipse and Jenkins use.

### What specific JGit operations does `GitIngestionService.java` perform?

| Operation | JGit Class Used | What It Does |
|---|---|---|
| Open/clone a repo | `Git.init()`, `Git.open()`, `.fetch()` | Creates or opens the bare clone |
| Walk commit history | `RevWalk`, `RevCommit` | Iterates commits in reverse-chronological order |
| Compare two commits | `DiffFormatter.scan(tree1, tree2)` | Finds which files changed |
| Read line-level changes | `DiffFormatter.toFileHeader(diff).toEditList()` | Counts lines added/deleted |
| Resolve HEAD | `git.getRepository().resolve("HEAD")` | Finds the tip of the default branch |
| Fetch PR refs | `RefSpec("+refs/pull/*/head:refs/pull/*")` | Downloads hidden GitHub PR commits |

### What does "bare repository cloning" mean?

A normal Git clone creates two things:
1. The Git metadata folder (`.git/`) — all the history, objects, refs
2. A **working directory** — the actual source code files checked out on disk

A **bare repository** skips step 2. It only stores the Git metadata. There's no working directory, no `src/` folder you can open, no `README.md` you can read with Notepad. It looks like this on disk:

```
repos-storage/netdata-netdata-a1b2c3d4/
├── HEAD          ← "pointer to the current branch"
├── config        ← "remote URL stored here"
├── objects/      ← "all commit data, file contents, trees"
└── refs/         ← "all branch and tag pointers"
```

**Why bare?** Because you don't need the working directory. You're not editing code — you're reading history. A bare clone:
- Uses ~40% less disk space (no duplicate file copies)
- Can't accidentally be corrupted by someone editing files
- Is the standard practice for server-side Git repositories (GitHub itself stores bare repos)

The code initiates this with:
```java
Git.init().setDirectory(repoFolder).setBare(true).call();
```

### What are GitHub PR references (`refs/pull/*/head`)?

In Git, a **ref** (short for reference) is just a named pointer to a commit. Think of it like a bookmark. `refs/heads/main` is a bookmark pointing to the latest commit on the `main` branch. `refs/tags/v1.0` is a bookmark pointing to the commit tagged as version 1.0.

GitHub creates a special hidden ref for every Pull Request: `refs/pull/123/head` points to the commit at the tip of PR #123's branch. This ref **does not exist in normal branches** — it's a GitHub-specific feature, and GitHub doesn't send it during a standard `git clone`.

To fetch these hidden PR refs, you need a special **RefSpec** — a mapping rule that tells Git "fetch `refs/pull/*/head` from the remote and store it locally as `refs/pull/*`":

```java
RefSpec prRefSpec = new RefSpec("+refs/pull/*/head:refs/pull/*");
```

The `+` prefix means "force-update even if it's not a fast-forward." The `*` is a wildcard that matches all PR numbers.

**Why bother?** Because later modules (GitHub Enrichment, Context Builder) need to link commits to the Pull Requests that merged them. Without these refs, PR data would be orphaned — you'd have PR metadata from the GitHub API but no way to connect it to actual commits.

---

## 3. The Full Ingestion Pipeline — Step by Step

Let's trace the exact journey from "repo is on disk" to "all commits are in PostgreSQL."

### Entry point: `processRepository()`

This is the main orchestration method in [`GitIngestionService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java#L239-L405).

---

### Step 1: Open the bare repo with JGit

```java
Path repoDir = computeStoragePath(repoUrl);

try (Git git = cloneRepositoryBare(repoUrl, repoDir)) { ... }
```

`computeStoragePath()` deterministically calculates the folder path from the repo URL using a hash. If the folder already exists, it opens it and fetches new changes. If it doesn't, it creates a fresh bare clone. This is **idempotent** — safe to run multiple times.

---

### Step 2: Find the HEAD and detect incremental mode

```java
ObjectId head = git.getRepository().resolve("HEAD");

Optional<Commit> latestStoredCommitOpt =
    commitRepository.findTopByRepositoryIdOrderByCommitDateDesc(repositoryId);

String latestStoredHash = latestStoredCommitOpt
    .map(Commit::getCommitHash)
    .orElse(null);
```

This is the **deduplication check** (explained more in Section 4). If there are already commits in the database, `latestStoredHash` will be set to the most recent one's SHA. Otherwise it's null, meaning "do a full ingest."

---

### Step 3: Walk the commit history

```java
try (RevWalk revWalk = new RevWalk(git.getRepository())) {
    RevCommit rootCommit = revWalk.parseCommit(head);
    revWalk.markStart(rootCommit);

    for (RevCommit commit : revWalk) {
        if (latestStoredHash != null && commit.getName().equals(latestStoredHash)) {
            break; // Stop at the last commit we already have
        }
        if (commitList.size() >= COUNT_LIMIT) break; // Safety cap at 350,000
        commitList.add(commit);
    }
}
```

`RevWalk` is JGit's commit graph traverser. Think of it like a cursor that walks backwards through time — starting at HEAD (the newest commit) and following parent pointers until it reaches the first commit ever made. It yields `RevCommit` objects, each of which represents one commit in history.

Each `RevCommit` gives you:
- `commit.getName()` — the full 40-character SHA hash (like `a1b2c3d4...`)
- `commit.getAuthorIdent()` — author name and email
- `commit.getCommitterIdent()` — committer name and email (can differ from author)
- `commit.getCommitTime()` — Unix timestamp of when the commit was made
- `commit.getFullMessage()` — the full commit message text
- `commit.getParents()` — array of parent commit pointers (usually 1, but 2+ for merges)
- `commit.getParentCount()` — how many parents (0 = first commit, 1 = normal, 2+ = merge)

---

### Step 4: Choose ingestion mode and filter

```java
IngestionMode mode = commitList.size() < FULL_THRESHOLD ? IngestionMode.FULL
                   : commitList.size() < SMART_THRESHOLD ? IngestionMode.SMART
                   : IngestionMode.ARCHITECTURE;
```

(Covered in depth in Section 5.)

---

### Step 5: Save commits in batches → `CommitBatchService`

```java
List<Commit> savedCommits = commitBatchService.saveCommitsInBatches(
    repositoryId, commitList, commitToBranchMap
);
```

This is where raw `RevCommit` (JGit) objects become `Commit` (database) entities. The batch service maps every field and saves them 500 at a time. It also runs **commit classification** in parallel (using `CommitClassificationService`) to label each commit as FEATURE, BUGFIX, REFACTOR, etc., based on keyword analysis of its commit message.

---

### Step 6: Process diffs in parallel

```java
List<DiffResult> allResults = processDiffsInParallel(commitList, commitCache, git.getRepository());
```

For every commit, the system compares it against its parent to find what changed. This is the most CPU-intensive part and runs in parallel across 6 threads. Covered in depth in Section 8.

What a diff tells you:
- Which files were added, deleted, modified, or renamed
- How many lines were added and deleted in each file

---

### Step 7: Flush file changes → `FileChangeBatchService`

```java
final int GLOBAL_BATCH_LIMIT = 3000;
List<CommitFileChange> globalBuffer = new ArrayList<>();

for (DiffResult result : allResults) {
    globalBuffer.addAll(result.changes());
    if (globalBuffer.size() >= GLOBAL_BATCH_LIMIT) {
        fileChangeBatchService.saveAllChanges(repositoryId, globalBuffer, fileCache);
        globalBuffer.clear();
    }
}
```

File changes are flushed to the database every 3,000 records — a balance between memory usage and database round-trips.

---

### Step 8: Update commit churn metrics

```java
partitionList(modifiedCommits, 2000).forEach(batch -> {
    commitRepository.saveAll(batch);
    commitRepository.flush();
});
```

After diffs are processed, each commit entity has been updated with `linesAdded`, `linesDeleted`, and `complexityScore` (= number of files changed). These updates are flushed back to the database in chunks of 2,000.

---

### Step 9: Fire the callback

```java
if (onCommitsIngested != null) {
    onCommitsIngested.run();
}
```

This `Runnable` was passed in from `RepositoryService`. Firing it triggers two parallel tasks: AST parsing and GitHub metadata enrichment. This is the handoff to Modules 3 and 4.

---

## 4. What is Deduplication and Why Does It Matter?

### The problem

Imagine you run `POST /api/repositories/analyze` on a repo that has 10,000 commits. The ingestion runs, saves all 10,000 commits to PostgreSQL. Then, a week later, 50 new commits are pushed to that repo. You trigger a refresh.

**Without deduplication:** The system would try to save all 10,050 commits again — re-inserting 10,000 rows that already exist. This would either fail with unique constraint violations, or silently create duplicates.

**With deduplication:** The system finds the most recent commit already in the database, walks backwards through history, and **stops the moment it hits that known commit.** Only the 50 new commits are processed.

### How it works in code

```java
Optional<Commit> latestStoredCommitOpt =
    commitRepository.findTopByRepositoryIdOrderByCommitDateDesc(repositoryId);

String latestStoredHash = latestStoredCommitOpt
    .map(Commit::getCommitHash)
    .orElse(null);
```

This is a single SQL query: "Give me the most recent commit we have in the database for this repo." That's the stopping point.

Then during the commit walk:
```java
if (latestStoredHash != null && commit.getName().equals(latestStoredHash)) {
    log.info("Reached existing commit {} - stopping incremental walk", ...);
    break;
}
```

The moment the RevWalk reaches that commit, it breaks out of the loop. Everything newer has already been added to `commitList`. Everything older is already in the database.

**This also means "refresh" is essentially free for repos with few new commits.** If only 5 commits are new, the walk stops at the 6th one. No work is duplicated.

---

## 5. The Three Adaptive Ingestion Modes

### Why adaptive modes exist

The Linux kernel repository has over **1.2 million commits.** If you tried to process every single one with full diff analysis, it would take hours of CPU time and generate terabytes of data. Meanwhile, a small personal project with 300 commits can easily handle full processing.

The system adapts based on the total number of commits detected.

### Mode 1: FULL (< 50,000 commits)

```java
private static final int FULL_THRESHOLD = 50_000;
```

**Real-world analogy:** A family reading every page of their album. Nothing is skipped.

Every commit is processed. Full diff analysis is performed. Every file change is recorded. This is the ideal mode — maximum data, maximum insight.

Used for: personal projects, small startup codebases, team repos with a few years of history.

---

### Mode 2: SMART (50,000–300,000 commits, 5x sampling)

```java
List<RevCommit> sampled = new ArrayList<>();
for (int i = 0; i < commitList.size(); i++) {
    if (i % 5 == 0) {
        sampled.add(commitList.get(i));
    }
}
```

**Real-world analogy:** Reading every 5th page of an encyclopedia instead of all of them. You lose some detail but still understand the overall structure.

Every 5th commit is processed. So a 100,000-commit repo becomes 20,000 commits. This is **systematic sampling** — not random, but every 5th item, which preserves the temporal distribution of changes.

**What is lost:** 80% of the fine-grained commit history. Minor bug fixes and small tweaks might be skipped.

**What is preserved:** The overall shape of development over time. Major changes, large commits, architectural shifts — these tend to be visible in every 5th sample.

Used for: large open-source projects (React, Vue, Django, Rails).

---

### Mode 3: ARCHITECTURE (> 300,000 commits, merges only)

```java
commitList = commitList.stream()
    .filter(c -> c.getParentCount() > 1)
    .collect(Collectors.toList());
```

**Real-world analogy:** Reading only the chapter titles of a 10,000-page reference manual. You understand the structure without reading every word.

Only **merge commits** (commits with 2+ parents) are processed.

**What is a merge commit?** When a developer finishes a feature branch and merges it back into `main`, Git creates a special merge commit that has two parents: the tip of `main` before the merge, and the tip of the feature branch. Every Pull Request creates one of these.

**Why are merge commits the most valuable?** Because they represent **decisions:** "We completed this feature, reviewed this PR, accepted this change." In a well-run project:
- Each merge commit = one completed feature or bug fix
- The merge commit message = what the PR was about
- The diff = the full feature's footprint

Used for: Linux kernel (1.2M+ commits), Git itself, Chromium, Firefox. You'd still capture tens of thousands of meaningful merge commits even in a huge repo.

**What is lost:** Individual developer commits. You see "merged feature X" but not the 12 intermediate commits that built it.

---

## 6. Key Classes and Their Responsibilities

### `GitIngestionService.java` — The Maestro

[`GitIngestionService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java) is the conductor of the entire ingestion orchestra. It doesn't save data itself — it delegates to other services. Its responsibilities:

1. **Storage path computation** — Where does this repo live on disk? (`computeStoragePath`)
2. **Bare clone management** — Clone if new, open and fetch if existing (`cloneRepositoryBare`)
3. **Commit collection** — Walk the history, apply deduplication (`RevWalk` loop)
4. **Mode selection** — FULL vs SMART vs ARCHITECTURE
5. **Diff orchestration** — Split commits into chunks, fire parallel diffs (`processDiffsInParallel`)
6. **Callback firing** — Signal downstream modules when commits are ready

It owns the big picture. Everything else is done by specialized services it calls.

---

### `CommitBatchService.java` — The Assembly Line for Commits

[`CommitBatchService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/CommitBatchService.java) takes a list of raw JGit `RevCommit` objects and converts them to JPA `Commit` entities, saving them 500 at a time.

**Why batch? Why not save one at a time?**

Imagine you need to insert 10,000 rows into a PostgreSQL table. If you do it one row at a time:

```
INSERT INTO commits (...) VALUES (...);   ← 1 network round-trip
INSERT INTO commits (...) VALUES (...);   ← 1 network round-trip
... × 10,000 times = 10,000 round-trips
```

That's 10,000 TCP packets, 10,000 parse cycles on the database server, 10,000 transaction flushes. This can take minutes.

With batch size 500:
```
INSERT INTO commits (...) VALUES (...), (...), ..., (...);   ← 1 round-trip for 500 rows
... × 20 times = 20 round-trips
```

500x fewer network operations. The same 10,000 rows might take 2-3 seconds instead of 5 minutes.

The service also runs **commit classification in parallel** (using `.parallelStream()`) before any DB writes happen, so classification doesn't hold a database connection open while it's computing.

After every batch of 500:
```java
commitRepository.saveAll(buffer);
commitRepository.flush();   ← Forces DB write immediately
entityManager.clear();      ← Releases all JPA-tracked entities from memory
buffer.clear();
```

The `entityManager.clear()` is critical — without it, JPA would keep all 10,000 commit objects in memory (the "first-level cache"), causing OutOfMemoryErrors on large repos.

---

### `FileChangeBatchService.java` — The Diff Accountant

[`FileChangeBatchService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/FileChangeBatchService.java) handles two concerns simultaneously:

1. **File entity management** — Every file path seen in any diff is tracked in the `files` table. If it's a new file, create a `FileEntity` row. If it's known, just update its `lastCommitId`.
2. **File change persistence** — Save the `CommitFileChange` records (the actual diff entries) in batches of 500.

It maintains a **file cache** (a `ConcurrentHashMap<String, FileEntity>`) that maps file paths to their database records. This cache is initialized once before processing starts and is shared across all diff processing. Without this cache, the system would need a DB query for every single file referenced in every diff — potentially millions of queries.

**The `/dev/null` check:**
```java
if ("/dev/null".equals(targetPath)) {
    continue;
}
```
In Git's unified diff format, deleted files show `/dev/null` as the new path. This check filters out such phantom paths before creating file records.

---

### `OnDemandDiffService.java` — The Lazy Diff Generator

[`OnDemandDiffService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java) implements **JIT (Just-In-Time) diff generation.**

**The problem it solves:** During bulk ingestion, storing the full diff content (the actual `+/-` text showing what lines changed) for every commit in every file would be enormous. Even a medium repo with 10,000 commits and 20 file changes per commit generates 200,000 diff entries. If each diff is 2KB of text, that's 400MB just for diff content — stored in PostgreSQL TEXT columns. That's wasteful if most diffs are never read.

**The solution:** During bulk ingestion, the system only stores *metadata* about diffs (which files changed, how many lines added/deleted). The actual diff *content* (the `+` and `-` lines) is **NOT stored upfront.**

When a user later requests `GET /api/commits/{hash}/diff` to actually view a specific diff:
1. `OnDemandDiffService.generateDiff(commitHash)` is called
2. It opens the bare repo on disk (the clone path is stored in the `Repository` entity)
3. It recomputes the diff on the fly using JGit
4. It applies guardrails (skip files > 500KB, skip minified files with >1000-char lines)
5. Returns the formatted diff content to the UI

This is a classic **compute-on-demand** vs **store-upfront** tradeoff. Most commits are never individually inspected — so why pre-compute and store all that text?

---

## 7. What Entities Get Populated by This Module?

### The `commits` Table (from `V1` migration, extended by `V9`)

This is the most important table. One row = one commit in history.

| Column | Type | What It Represents |
|---|---|---|
| `id` | BIGSERIAL | Internal database ID |
| `repository_id` | BIGINT | Foreign key → `repositories.id` |
| `commit_hash` | VARCHAR(40) | The full 40-char Git SHA (e.g. `a1b2c3d4...`) |
| `short_hash` | VARCHAR(10) | Abbreviated SHA (first 7 chars, e.g. `a1b2c3d`) |
| `author_name` | VARCHAR | Who *wrote* the code |
| `author_email` | VARCHAR | Author's email |
| `committer_name` | VARCHAR | Who *applied* the commit (often same as author, but not for cherry-picks or PRs) |
| `committer_email` | VARCHAR | Committer's email |
| `commit_message` | TEXT | The full commit message |
| `commit_date` | TIMESTAMP | When the commit was made |
| `parent_hashes` | TEXT | Comma-separated parent SHA(s). Two parents = merge commit |
| `branch_name` | VARCHAR | Branch name (stored as "unknown" due to the branch detection disable) |
| `classification` | VARCHAR | FEATURE / BUGFIX / REFACTOR / CHORE / UNKNOWN (set by CommitClassificationService) |
| `complexity_score` | INTEGER | Number of files changed in this commit — a proxy for how complex the change is |
| `lines_added` | INTEGER | Total lines added across all files in this commit (added by V9) |
| `lines_deleted` | INTEGER | Total lines deleted across all files (added by V9) |

**What is "churn" and why is it stored?**

"Churn" in software development refers to the amount of code being changed (added or deleted) in a given period. `lines_added + lines_deleted` = total churn for a commit.

Storing churn at the commit level (not just at the file-change level) enables very fast aggregate queries like:
- "What's the most disruptive commit in this repository?" (highest churn)
- "Who produces the most churn per commit?" (contributor analysis)
- "Is churn increasing over time?" (codebase stability trend)

These queries can run as simple `ORDER BY lines_added + lines_deleted DESC` without joining to `commit_file_changes` at all.

---

### The `files` Table (from `V1` migration)

One row = one unique source file ever seen in the repository.

| Column | What It Represents |
|---|---|
| `repository_id` | Which repository this file belongs to |
| `file_path` | The full path relative to repo root (e.g., `src/main/java/Service.java`) |
| `status` | `active` = file still exists; could be extended to `deleted` |
| `first_commit_id` | The earliest commit that created this file |
| `last_commit_id` | The most recent commit that touched this file |

The `(repository_id, file_path)` pair has a UNIQUE constraint, preventing duplicates across repo refreshes.

**Why track files separately?** Because many other features need file-level data:
- AST Parsing needs file records to attach function entities to
- Hotspot detection queries "which files appear most often in `commit_file_changes`?"
- Context Builder needs to know which files are related to a query

---

### The `commit_file_changes` Table (from `V1` migration)

This is the **biggest table** — potentially millions of rows. One row = one file touched in one commit.

| Column | What It Represents |
|---|---|
| `commit_id` | Which commit made this change |
| `file_id` | Which file was changed (FK to `files`) |
| `change_type` | `ADD`, `MODIFY`, `DELETE`, `RENAME`, `COPY` |
| `old_path` | Path before the change (useful for renames) |
| `new_path` | Path after the change |
| `lines_added` | Lines added to this specific file in this commit |
| `lines_deleted` | Lines deleted from this specific file in this commit |
| `diff_content` | NULL during ingestion; only populated by OnDemandDiffService on request |

---

### Flyway Migrations That Set These Up

**V1 (`V1__create_core_tables.sql`):** Creates all three tables (`commits`, `files`, `commit_file_changes`) with their initial schema. Also creates database indexes on frequently-queried columns like `commit_hash`, `commit_date`, and `repository_id`.

**V9 (`V9__add_commit_line_counts.sql`):** Adds `lines_added` and `lines_deleted` columns to the `commits` table, and creates a composite index `idx_commits_churn` on `(repository_id, lines_added, lines_deleted)`. This migration exists because these columns were added later — the initial design didn't store churn at the commit level, only at the file-change level.

**V11 (`V11__add_sequences_for_hibernate_batching.sql`):** Creates PostgreSQL sequences for all major tables. This is a critical enabler for Hibernate batch inserts (explained in Section 10).

**V12 (`V12__fix_repository_id_seq_increment.sql`):** A targeted fix that changes the `repository_id_seq` increment from 500 back to 1. Why? Because repositories are created rarely (one per analyzed repo), using an increment of 500 would waste 499 ID slots per repository. The fix corrects this oversight from V11.

---

## 8. How Does Parallel Processing Work Here?

### What is a thread pool?

Imagine a restaurant kitchen. You could hire one chef and have them cook every dish sequentially. Or you could hire 6 chefs and have them work simultaneously. A **thread pool** is the software equivalent of hiring multiple chefs.

In Java, you pre-create a pool of worker threads that stay alive, waiting for tasks. When a task arrives, one idle thread picks it up. When done, the thread returns to the pool and waits for the next task. This avoids the overhead of creating and destroying threads for every task.

### The `diffExecutor` in `AsyncConfig.java`

```java
@Bean(name = "diffExecutor")
public Executor diffExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(diffThreads);    // 6 threads (from application.yml)
    executor.setMaxPoolSize(diffThreads);    // Also 6 — fixed, not elastic
    executor.setQueueCapacity(diffQueueCapacity); // 200 tasks can queue
    executor.setThreadNamePrefix("DiffWorker-");
    executor.initialize();
    return executor;
}
```

From `application.yml`:
```yaml
ingestion:
  diff:
    threads: 6
    chunk-size: 1000
```

Six threads are dedicated to diff processing. Why specifically diff processing? Because diff computation is CPU-bound (it's comparing tree structures, counting line edits), not I/O-bound. Having 6 parallel threads on a modern multi-core machine means 6 diffs can be computed simultaneously.

The database connections are NOT the bottleneck here — the CPU work of comparing file trees is. That's why a dedicated diff executor separate from the general `taskExecutor` makes sense.

### How parallel diff processing works

```java
List<List<RevCommit>> partitions = partitionList(commitList, chunkSize);
// chunkSize = max(500, totalCommits / (cores * 2))

List<CompletableFuture<List<DiffResult>>> futures = partitions.stream()
    .map(chunk -> CompletableFuture.supplyAsync(() -> {
        // Each lambda runs in a DiffWorker thread
        try (DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE);
             RevWalk localWalk = new RevWalk(gitRepo)) {
            // Process all commits in this chunk...
        }
    }, diffExecutor))
    .collect(Collectors.toList());
```

The commit list is split into **chunks.** Each chunk is sent to a `DiffWorker-*` thread as a `CompletableFuture`. All futures run in parallel. When they all finish, results are collected with:

```java
return futures.stream()
    .flatMap(f -> f.join().stream())
    .collect(Collectors.toList());
```

### Thread safety: why each thread gets its own `DiffFormatter` and `RevWalk`

Both `DiffFormatter` and `RevWalk` are **not thread-safe.** If six threads shared one `DiffFormatter`, they'd corrupt each other's state. The code handles this correctly:

```java
// ✅ Each thread gets its OWN DiffFormatter + RevWalk — thread-safe
try (DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE);
     RevWalk localWalk = new RevWalk(gitRepo)) {
```

Each thread creates its own instances. The underlying `gitRepo` (JGit's `Repository` object) IS safe to share for read-only access — multiple threads can read the same Git object store concurrently.

### Risk of parallel processing: out-of-order saves

When 6 threads each process a chunk and return results, the results come back in an unpredictable order. Is that a problem here?

**No, for an important reason:** The results are collected into `allResults` and only then written to the database **sequentially** (the `for (DiffResult result : allResults)` loop). So the parallel part is purely the CPU-intensive diff computation. The database writes remain single-threaded, avoiding race conditions entirely.

---

## 9. How Does This Module Connect to Everything Else?

```
                    ┌─────────────────────────────────────┐
                    │         Module 1: Repository         │
                    │         Management                   │
                    │                                      │
                    │  POST /api/repositories/analyze      │
                    │  → Creates Repository record          │
                    │  → Calls analyzeRepository()          │
                    └────────────────┬────────────────────┘
                                     │ calls gitIngestionService.processRepository()
                                     ▼
                    ┌─────────────────────────────────────┐
                    │   Module 2: Git History Ingestion    │  ← YOU ARE HERE
                    │                                      │
                    │  • Clones repo (bare) on disk        │
                    │  • Walks commit history (JGit)       │
                    │  • Saves → commits table             │
                    │  • Saves → files table               │
                    │  • Saves → commit_file_changes table │
                    └────────────────┬────────────────────┘
                                     │ fires onCommitsIngested callback
                          ┌──────────┴──────────┐
                          ▼                      ▼
         ┌─────────────────────┐    ┌──────────────────────────┐
         │ Module 3: AST Parse │    │ Module 4: GitHub          │
         │                     │    │ Enrichment                │
         │ Reads files table   │    │                           │
         │ → functions table   │    │ Fetches PRs/Issues from   │
         │                     │    │ GitHub API                │
         └─────────────────────┘    │ → pull_requests table     │
                                    │ → issues table            │
                                    │ Commits → PRs linking     │
                                    └──────────────────────────┘
                          │
                          ▼
         ┌───────────────────────────────────────────────────────┐
         │  All Downstream Consumers (depend on commits data)     │
         │                                                        │
         │  • Analytics: hotspot detection (files table)          │
         │  • Analytics: contributor analysis (commits table)     │
         │  • Analytics: timeline (commits.commit_date)           │
         │  • Context Builder: AI prompt construction             │
         │      (needs commit messages, file changes, dates)      │
         │  • Commit Classification: reads & labels commits       │
         │  • Search: full-text search on commit_message          │
         └───────────────────────────────────────────────────────┘
```

**Why can't ingestion run without Module 1?**

Module 2 needs the `repositoryId` to associate all commits with the correct repository foreign key. Without a `Repository` row in the database, the `repository_id` foreign key constraint would fail. Also, Module 1 is responsible for ensuring the repo isn't already being processed (the `PROCESSING` status guard) — preventing double-ingestion.

**Why can't anything downstream run without Module 2?**

- Commit Classification needs `Commit` rows to classify
- GitHub Enrichment needs `Commit` rows to link PRs/Issues to specific commits via SHA matching
- AST Parsing needs `FileEntity` rows (created by ingestion) to know which files to parse
- Analytics endpoints would return empty results with no commits in the database
- Context Builder / AI would have no history to reason about

Module 2 is the **foundation** of the entire analysis pipeline.

---

## 10. Storage and Configuration Details

### What is stored on disk vs in the database?

| What | Where | Why |
|---|---|---|
| Raw Git objects (commits, trees, blobs) | Disk (bare clone) | Binary data, efficient Git format, needed for diff recomputation |
| Commit metadata (hash, author, date, message) | PostgreSQL | Queryable, searchable, relational |
| File change statistics (lines+/-) | PostgreSQL | Fast aggregate queries (hotspot analysis) |
| Full diff content (+/- lines) | Neither (computed on-demand) | Too large to store for all commits; only fetched when user views a specific diff |
| File paths | PostgreSQL | Relational linking, hotspot queries |

**Why keep the bare clone on disk permanently?**

Because `OnDemandDiffService` needs it every time a user requests a diff. Without the clone, you'd need to re-download the repository from GitHub every time — which would be extremely slow and would hit GitHub's rate limits.

### `StorageConfig.java`

```java
@ConfigurationProperties(prefix = "repo.storage")
public class StorageConfig {
    private String path = System.getProperty("user.home") + "/.code-archaeology/repos-storage";
}
```

This reads from `application.yml`:
```yaml
repo:
  storage:
    path: ${user.home}/.code-archaeology/repos-storage
```

The root directory for all bare clones. Each repo gets a subdirectory under here, named with a human-readable hash like `netdata-netdata-a1b2c3d4`.

### Hibernate batch insert mode

From `application.yml`:
```yaml
jpa:
  properties:
    hibernate:
      jdbc:
        batch_size: 500
        batch_versioned_data: true
        order_inserts: true
        order_updates: true
```

Without these settings, even if your Java code does `saveAll(500_entities)`, Hibernate would still execute 500 individual INSERT statements one by one. With `batch_size: 500`, Hibernate groups them into a single multi-row INSERT.

`order_inserts: true` sorts all pending INSERTs by table before executing them, which maximizes batch grouping (you don't want to interleave inserts to `commits` and `files` within the same batch).

### Why V11 sequences are critical for Hibernate batching

Here's the specific technical trap that V11 fixes.

By default, JPA uses `GenerationType.IDENTITY` for primary keys, which means "let the database auto-assign the next ID." PostgreSQL's `BIGSERIAL` does this.

The problem: IDENTITY strategy forces Hibernate to execute each INSERT immediately and then read back the generated ID before continuing to the next entity. It **cannot batch** inserts because it needs the ID immediately to wire up relationships.

The solution is switching to `GenerationType.SEQUENCE`, where Hibernate pre-allocates a block of IDs from the database sequence. It can then assign IDs to all 500 entities in memory first, batch-insert them all at once, and never need to round-trip the database for IDs.

```java
// From Commit.java:
@GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "commit_seq")
@SequenceGenerator(name = "commit_seq", sequenceName = "commit_id_seq", allocationSize = 500)
private Long id;
```

`allocationSize = 500` matches `batch_size = 500`. Hibernate asks the DB for blocks of 500 IDs at a time (the sequence increments by 500, as set in V11). This means for every 500 commits you insert, there's exactly 1 sequence call to the database, followed by 1 batch INSERT.

**V12** fixed a bug where `repository_id_seq` was also set to increment by 500 (from V11), which would waste 499 IDs every time a repository was created. V12 resets it to increment by 1.

---

## 11. Beginner Questions Answered

### "Why clone as a 'bare' repo instead of a normal one?"

A normal clone creates a working directory — checked-out source files that take up space and can be accidentally modified. You'd need 2x the disk space (objects + working files). Since this system never needs to *edit* the code, only *read its history*, a bare clone is the right choice. It's like keeping a filing cabinet of blueprints without also maintaining a finished building.

### "Why not just call `git log` in a shell instead of using JGit?"

Three reasons:
1. **Speed:** Spawning OS processes is far slower than JVM method calls. For 50,000 commits, the difference is minutes vs seconds.
2. **Reliability:** Parsing text output from `git log` is fragile. Multi-line commit messages, special characters, and encoding issues will break your parser.
3. **Programmatic access:** JGit gives you diff objects, tree objects, blob loaders — rich data structures you can't get cleanly from text output.

### "Why store every file change for every commit — isn't that a lot of data?"

Yes, it's a lot of data — but it's the foundation of every valuable analysis the system provides:
- **Hotspot analysis** requires knowing which files appear most often across commits
- **Contributor ownership** requires knowing which files each developer touched
- **Impact analysis** requires knowing the scope of each commit

Without this data, you have commit messages but no idea *what* actually changed. Think of the `commit_file_changes` table as the **searchable index** of your codebase's entire evolution.

That said, the system is careful not to store the actual diff *content* (the lines themselves) for every change — only metadata (which file, what type of change, how many lines). The content is computed on demand.

### "What is a 'ref' in Git (`refs/pull/*/head`) — explain from zero?"

Imagine Git's object store as a giant content-addressable warehouse. Every commit has a 40-character address (SHA hash). To work with commits by name rather than address, Git uses **refs** — named pointers.

A ref is just a text file on disk that contains a SHA hash. `refs/heads/main` is a file whose content is the SHA of the latest commit on `main`. When you push a new commit, this file is updated to point to the new SHA.

GitHub creates extra refs beyond standard branches:
- `refs/pull/1/head` → points to the latest commit of PR #1's source branch
- `refs/pull/2/head` → points to the latest commit of PR #2's source branch

These aren't downloaded by a normal `git clone` because they're GitHub-specific extensions. The `RefSpec("+refs/pull/*/head:refs/pull/*")` is an explicit instruction: "For every PR ref on the remote, download it and store it locally."

### "Why does the system use a hash for storage paths instead of the repo ID?"

This is a deliberate design choice for cloud safety. If the storage path used the database ID (e.g., `repos-storage/42/`), then:

1. If the database is deleted and recreated, repository IDs would be different
2. The same repo could be cloned twice under different IDs
3. The path wouldn't be deterministic — you'd need a DB query just to find where a repo lives

By using a hash of the URL (`repos-storage/netdata-netdata-a1b2c3d4/`), the path is:
- **Deterministic:** The same URL always gives the same path, regardless of DB state
- **Human-readable:** You can identify which repo is in which folder
- **Idempotent:** Ingestion can be safely retried — it finds the existing folder and opens it

The code stores the computed path back into the DB (`repo.setClonePath(clonePath)`) so future operations (like `OnDemandDiffService`) can locate the clone without recomputing the hash.

---

## Summary: The Module in One Paragraph

The Git History Ingestion module takes over immediately after Module 1 creates a `Repository` record and triggers `analyzeRepository()`. Using JGit, it either clones or opens a bare repository on disk, then walks the entire commit history using a `RevWalk` cursor. Before saving anything, it checks the database for the most recent stored commit — stopping the walk early if this is a refresh rather than a first-time ingestion. Based on total commit count, it selects one of three adaptive modes (FULL/SMART/ARCHITECTURE) to keep processing tractable for massive repositories. Commits are saved 500 at a time via `CommitBatchService` using Hibernate's batch insert mode, enabled by database sequences from the V11 migration. Diffs are processed in parallel across 6 `DiffWorker` threads, with each thread owning its own `DiffFormatter` and `RevWalk` for thread safety. File change records are accumulated and flushed to `commit_file_changes` in batches of 3,000. Once all commits are in the database, a callback fires to trigger AST parsing and GitHub enrichment in parallel — feeding all downstream analytics, AI context building, and search features with the structured historical data they depend on.
