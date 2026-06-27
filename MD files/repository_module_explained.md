# 📖 Repository Management Module — Complete Beginner's Guide

> **Codebase:** Code Archaeology System (Spring Boot)  
> **Module path:** `src/main/java/com/codearcheology/repository/`

---

## 1. What Problem Does This Module Solve?

Imagine you join a large open-source project — say, a web server with 5 years of history and 40,000 commits.  
You want to answer questions like:
- *Who changed this file the most?*
- *When did the team go through a period of intense churn?*
- *What files are touched together in almost every commit?*

If this module **did not exist**, you would have to:

1. Manually clone the repository to your laptop with `git clone`.
2. Run raw `git log` commands to read thousands of commits line by line.
3. Write one-off scripts to aggregate authors, file changes, and timelines.
4. Repeat all of this for **every** repository you want to understand.
5. Get no REST API — so AI agents or dashboards couldn't access any of it.

This module **eliminates all of that**. It is the **front door** of the whole system. You send it a URL, and it:

1. Clones the repository to disk.
2. Walks every commit in its history.
3. Extracts all meaningful data (authors, messages, file changes, line counts).
4. Saves everything to a PostgreSQL database.
5. Exposes it all through clean REST API endpoints.

It is the difference between **digging through a filing cabinet yourself** vs **asking a librarian who already indexed everything**.

---

## 2. Architecture Map: Every File and What It Does

Before diving into capabilities, here is a map so you can follow the code:

```
repository/
│
├── controller/
│   └── RepositoryController.java   ← The HTTP front door. Receives API requests from clients.
│
├── entity/
│   ├── Repository.java             ← The database table for a repository (url, status, clonePath…)
│   ├── Commit.java                 ← One row per Git commit
│   └── CommitFileChange.java       ← One row per file changed in a commit
│
├── repository/  (JPA interfaces — Spring generates the SQL automatically)
│   ├── RepositoryRepository.java   ← findByUrl(), findById(), delete()…
│   ├── CommitRepository.java       ← countByRepositoryId(), findTopByDate()…
│   └── FileRepository.java         ← findByRepositoryId()…
│
├── service/
│   ├── RepositoryService.java      ← The BRAIN. Orchestrates clone → ingest → save → status.
│   ├── GitIngestionService.java    ← The GIT ENGINE. Clones, walks commits, extracts diffs.
│   ├── CommitBatchService.java     ← Saves commits to DB in efficient batches.
│   └── FileChangeBatchService.java ← Saves file changes to DB in efficient batches.
│
└── ingestion/
    └── IngestionMode.java          ← Enum: FULL / SMART / ARCHITECTURE (repo size adaptation)
```

**Flow summary:** `HTTP Request → Controller → RepositoryService → GitIngestionService → DB`

---

## 3. Capability #1 — `POST /api/repositories/analyze`

### What it does
You POST a JSON body like `{ "url": "https://github.com/spring-projects/spring-boot.git" }` and the system starts cloning and analyzing that repo asynchronously. It responds **immediately** with `{ "status": "PROCESSING" }` — it does not make you wait.

### Why it is needed
Cloning a large repo can take minutes. Analyzing 40,000 commits can take several more. A synchronous API would time out. So this endpoint fires off the heavy work in a **background thread** and returns right away, letting you poll `/status` to track progress.

### How it works — step by step

#### Step 0: HTTP request arrives at the Controller
```java
// RepositoryController.java  (line 44-61)
@PostMapping("/analyze")
public ResponseEntity<?> analyzeRepository(@RequestBody Map<String, String> request) {
    String repoUrl = request.get("url");
    repositoryService.analyzeRepository(repoUrl);    // fires off async
    return ResponseEntity.ok(Map.of("status", "PROCESSING", ...));
}
```
The controller just validates the URL is not blank, then hands off to `RepositoryService` and returns immediately.

---

#### Step 1: Deduplication check
```java
// RepositoryService.java  (line 54-88)
Optional<Repository> existing = repositoryRepository.findByUrl(repoUrl);
```
Before touching the filesystem or network, the service asks the database: *"Have we seen this URL before?"*

- If it is **already PROCESSING** → bail out immediately. No double work.
- If it is **COMPLETED** → allow re-analysis (user may want a re-run). Set status back to PROCESSING.
- If it is **brand new** → create a fresh `Repository` row in the database.

This is called **idempotency** — you can call the same endpoint multiple times without creating duplicates.

---

#### Step 2: Save a placeholder record immediately
```java
repository.setStatus("PROCESSING");
repository = repositoryRepository.save(repository);
```
Even before a single byte of Git data is fetched, the system writes a row to the DB with `status = PROCESSING`. This means a client polling `/status` gets a real answer instantly, not a 404.

---

#### Step 3: Compute the storage path (deterministic, not random)
```java
// GitIngestionService.java  (line 84-113)
String urlHash = generateUrlHash(repoUrl);
// Example: "spring-projects/spring-boot.git"  →  "spring-projects-spring-boot-a3f8b1c2"
return root.resolve(urlHash);
```
The path on disk is derived from a **hash of the URL**, not from a random ID. This means:
- The same URL always maps to the same folder.
- If the process restarts mid-clone, it can detect and resume the same folder.
- It is safe to run in a cloud environment where IDs might differ across deployments.

---

#### Step 4: Clone or Fetch (with integrity checks)
```java
// GitIngestionService.java  (line 132-235)
public Git cloneRepositoryBare(String repoUrl, Path repoDir) {
    if (repoFolder.exists() && repoFolder.list().length > 0) {
        // Folder already exists — validate it before opening
        if (!isValidBareRepository(repoFolder)) {
            throw new IllegalStateException("Incomplete clone detected...");
        }
        git = Git.open(repoFolder);
        git.fetch()...call();   // Just fetch new changes
        return git;
    }
    // Fresh clone: git init (bare) + git fetch
    Git git = Git.init().setBare(true).call();
    git.fetch().setRefSpecs(...prRefSpec...).call();
    return git;
}
```

A **bare** clone means Git stores only the `.git` internals (history, objects) without a working copy of files. This saves significant disk space.

The method also fetches **hidden GitHub Pull Request refs** (`+refs/pull/*/head:refs/pull/*`) — these are not visible with a normal `git clone` but are accessible if you know the magic RefSpec.

Before opening an existing folder, it runs `isValidBareRepository()` which checks for `HEAD`, `config`, `objects/`, and `refs/` — if any are missing, it means a previous clone was interrupted and throws a clear error rather than silently corrupting data.

---

#### Step 5: Walk commit history and decide ingestion mode
```java
// GitIngestionService.java  (line 279-322)
List<RevCommit> commitList = new ArrayList<>();
// Walk every commit from HEAD backwards
for (RevCommit commit : revWalk) {
    if (latestStoredHash != null && commit.getName().equals(latestStoredHash)) {
        break;  // Incremental: stop at what we already have
    }
    commitList.add(commit);
}

// Decide mode based on repo size:
IngestionMode mode = commitList.size() < 50_000  ? IngestionMode.FULL
                   : commitList.size() < 300_000 ? IngestionMode.SMART
                   : IngestionMode.ARCHITECTURE;
```

This is the **adaptive ingestion system** — one of the smartest parts of the module:

| Mode | Repo Size | What it does |
|------|-----------|--------------|
| `FULL` | < 50,000 commits | Process every single commit with full diff analysis |
| `SMART` | 50K–300K commits | Sample every 5th commit to keep processing time manageable |
| `ARCHITECTURE` | > 300K commits | Only process **merge commits** (commits with 2+ parents) — these represent architectural decisions and branch merges |

This allows the system to handle tiny hobby repos and massive monorepos like the Linux kernel without changing a single line of code.

---

#### Step 6: Save commits in batches
```java
// GitIngestionService.java  (line 335-348)
List<Commit> savedCommits = commitBatchService.saveCommitsInBatches(
    repositoryId, commitList, commitToBranchMap
);
```
Rather than inserting commits one by one (which would cause N separate SQL `INSERT` statements for N commits), they are saved in bulk batches. For a 10,000 commit repo, this turns 10,000 round-trips to the database into ~20.

---

#### Step 7: Process diffs in parallel
```java
// GitIngestionService.java  (line 365)
List<DiffResult> allResults = processDiffsInParallel(commitList, commitCache, git.getRepository());
```
Calculating diffs (which files changed, how many lines were added/deleted) is the most expensive part. The system divides the commit list into **chunks** based on how many CPU cores are available, then processes each chunk in a separate thread simultaneously.

Each thread gets its own `DiffFormatter` and `RevWalk` — these are JGit objects that are NOT thread-safe, so each thread has its own copy. This is a subtle but critical design choice.

For each file changed in each commit, it records:
- `changeType`: ADD / MODIFY / DELETE / RENAME
- `linesAdded` and `linesDeleted` (the churn metric)
- `oldPath` and `newPath` (for renames)

---

#### Step 8: Fire callback → trigger parallel post-processing
```java
// RepositoryService.java  (line 116-143)
Runnable onCommitsIngested = () -> {
    // Fork A: AST parse the HEAD commit (understand current code structure)
    CompletableFuture.runAsync(() -> treeSitterParserService.parseHeadCommit(...), taskExecutor);

    // Fork B: Fetch PRs and Issues from GitHub API (metadata enrichment)
    CompletableFuture.runAsync(() -> enrichmentService.ingestRepositoryMetadata(...), taskExecutor);
};

gitIngestionService.processRepository(repoUrl, repo.getId(), onCommitsIngested);
```
Once all commits are saved, the ingestion service calls back into `RepositoryService` which fires **two parallel tasks**:
1. AST parsing of the current HEAD (tree-sitter analysis of code structure)
2. GitHub API enrichment (pulling PR and Issue data to link to commits)

These run **concurrently** with each other, maximizing throughput.

---

#### Step 9: Mark as COMPLETED (or FAILED)
```java
// RepositoryService.java  (line 159-165)
repo.setTotalCommits((int) totalCommits);
repo.setStatus("COMPLETED");
repo.setLastAnalyzedAt(LocalDateTime.now());
repositoryRepository.save(repo);
```
When everything finishes, the status flips to `COMPLETED`. If **anything** in the try block throws an exception, the catch block flips it to `FAILED`.

---

## 4. Capability #2 — `POST /api/repositories/{id}/refresh`

### What it does
Updates a previously analyzed repository with **only** the commits added since the last analysis — without re-processing the entire history.

### Why it is needed
If you analyzed a repo 2 weeks ago and just want the last 50 new commits, it would be wasteful and slow to re-clone and re-walk all 10,000 old commits. Refresh is the efficient, incremental update path.

### How it works

```java
// GitIngestionService.java  (line 265-276)
Optional<Commit> latestStoredCommitOpt =
    commitRepository.findTopByRepositoryIdOrderByCommitDateDesc(repositoryId);

String latestStoredHash = latestStoredCommitOpt
    .map(Commit::getCommitHash)
    .orElse(null);  // null means: full ingestion, no stopping point

if (latestStoredHash != null) {
    log.info("Incremental ingestion mode: stopping at commit {}", latestStoredHash.substring(0, 8));
}
```

The key mechanism: when walking commits from HEAD, the system **checks every commit hash** against `latestStoredHash`. The moment it finds the hash it already has, it calls `break` and stops the walk.

This means a repo with 12,000 historical commits and 50 new ones will only process those 50.

The `lastMetadataSync` timestamp is also updated **before** GitHub API calls begin, so the next refresh window is correctly set.

---

## 5. Capability #3 — `DELETE /api/repositories/{id}`

### What it does
Removes all database records for a repository **and** deletes the cloned files from disk.

### How it works

```java
// RepositoryService.java  (line 311-334)
public void deleteRepository(Long id) {
    Repository repository = repositoryRepository.findById(id)
        .orElseThrow(...);

    // Step 1: Delete from disk
    if (repository.getClonePath() != null) {
        Path storePath = Path.of(repository.getClonePath());
        if (Files.exists(storePath)) {
            FileSystemUtils.deleteRecursively(storePath.toFile());  // recursive folder delete
        }
    }

    // Step 2: Delete from database (cascades to commits, files, changes)
    repositoryRepository.delete(repository);
}
```

Two things happen in order:
1. **Filesystem cleanup first**: The cloned Git directory (which can be gigabytes) is deleted recursively. If this fails, the error is logged but is treated as **non-fatal** — the DB deletion still proceeds.
2. **Database cascade**: Deleting the `Repository` row cascades to all child tables — `commits`, `commit_file_changes`, `files`, etc. This is handled by JPA/PostgreSQL foreign key constraints.

> **Note:** There is also `DELETE /api/repositories/{id}/cleanup` which is a "nuclear" version — it does the same thing but is documented as the "full cleanup" endpoint. The core logic is identical.

---

## 6. Capability #4 — Repository Listing (`GET /api/repositories` and `GET /api/repositories/{id}`)

### What they do
- `GET /api/repositories` — Returns a list of **all** repositories ever submitted for analysis.
- `GET /api/repositories/{id}` — Returns details for one specific repository by its database ID.

### How they work

```java
// RepositoryService.java  (line 212-231)
public List<RepositoryDTO> getAllRepositories() {
    return repositoryRepository.findAll()
        .stream()
        .map(this::mapToDTO)
        .toList();
}

private RepositoryDTO mapToDTO(Repository repository) {
    RepositoryDTO dto = new RepositoryDTO();
    dto.setId(repository.getId());
    dto.setUrl(repository.getUrl());
    dto.setName(repository.getName());
    dto.setStatus(repository.getStatus());
    dto.setTotalCommits(repository.getTotalCommits());
    dto.setEnrichmentStatus(repository.getEnrichmentStatus());
    dto.setPrCount(repository.getPrCount());
    dto.setIssueCount(repository.getIssueCount());
    return dto;
}
```

The `mapToDTO` method is a **projection** — it converts the internal `Repository` entity (which has database-specific fields like `clonePath`) into a clean `RepositoryDTO` safe to expose publicly. This is a standard Spring best practice: you never expose your raw entity objects through an API.

---

## 7. Capability #5 — Status Tracking: `GET /api/repositories/{id}/status`

### The status lifecycle

A repository goes through these status values over its lifetime:

```
           User sends POST /analyze
                    │
                    ▼
             ┌─────────────┐
             │  PROCESSING  │  ← "I started. Hold on."
             └──────┬──────┘
                    │ Clone + ingest completes
                    ▼
             ┌─────────────┐
             │  COMPLETED  │  ← "Done! All data is ready."
             └──────┬──────┘
                    │
          User sends POST /refresh
                    │
                    ▼
             ┌─────────────┐
             │   UPDATING  │  ← "Incremental refresh in progress."
             └──────┬──────┘
                    │ Refresh completes
                    ▼
             ┌─────────────┐
             │  COMPLETED  │  ← Back to done.
             └─────────────┘

     (Any stage can transition to:)
             ┌─────────────┐
             │   FAILED    │  ← "Something went wrong. Check logs."
             └─────────────┘
```

### How it works
The status is just a plain `String` column on the `repositories` table. The service updates it at key checkpoints:

| Point in code | Status set to |
|---------------|---------------|
| Analyze starts | `PROCESSING` |
| It is a known repo being refreshed | `UPDATING` |
| All ingestion finishes | `COMPLETED` |
| Refresh starts | `UPDATING` |
| Refresh finishes | `COMPLETED` |
| Any exception is caught | `FAILED` |

The status endpoint reads this column and returns it:
```java
// RepositoryService.java  (line 290-301)
public RepositoryStatusDTO getRepositoryStatus(Long id) {
    Repository repository = repositoryRepository.findById(id).orElseThrow(...);
    RepositoryStatusDTO dto = new RepositoryStatusDTO();
    dto.setStatus(repository.getStatus());
    dto.setTotalCommits(repository.getTotalCommits());
    return dto;
}
```

---

## 8. Bonus: The Repository Entity — What Gets Stored

The `Repository.java` entity is the **single source of truth** for everything the system knows about a repo. Here are all its fields explained:

| Field | Type | Meaning |
|-------|------|---------|
| `id` | Long | Auto-generated database ID |
| `url` | String | The Git remote URL (unique constraint — no duplicates) |
| `name` | String | Extracted from URL (e.g., `spring-boot`) |
| `clonePath` | String | Where on disk the bare clone lives |
| `status` | String | `PROCESSING` / `COMPLETED` / `FAILED` / `UPDATING` |
| `totalCommits` | Integer | Count of commits stored in DB (updated after ingestion) |
| `createdAt` | LocalDateTime | When this record was first created |
| `updatedAt` | LocalDateTime | Last time any field changed (auto-updated by `@PreUpdate`) |
| `lastAnalyzedAt` | LocalDateTime | When ingestion last completed successfully |
| `lastAccessedAt` | LocalDateTime | Useful for LRU eviction if disk gets full |
| `lastMetadataSync` | LocalDateTime | Starting point for the NEXT refresh window |
| `enrichmentStatus` | Enum | `PENDING / FETCHING_PRS / FETCHING_ISSUES / LINKING / COMPLETED / FAILED` |
| `prCount` | Integer | How many Pull Requests were indexed from GitHub API |
| `issueCount` | Integer | How many Issues were indexed from GitHub API |

---

## 9. The Full Request Journey (End-to-End Summary)

```
Client (curl / AI agent / UI)
│
│  POST /api/repositories/analyze
│  Body: { "url": "https://github.com/torvalds/linux.git" }
│
▼
RepositoryController.analyzeRepository()
│  └─ Validates URL is not blank
│  └─ Calls repositoryService.analyzeRepository() ← returns immediately
│  └─ Returns HTTP 200: { "status": "PROCESSING" }
│
▼ (in background thread via @Async)
RepositoryService.analyzeRepository()
│  ├─ Deduplication check (findByUrl)
│  ├─ Creates/updates Repository row → status = PROCESSING
│  ├─ Saves clone path to DB (URL hash-based)
│  └─ Calls gitIngestionService.processRepository()
│
▼
GitIngestionService.processRepository()
│  ├─ Computes deterministic storage path
│  ├─ cloneRepositoryBare():
│  │    ├─ If exists: validate + git fetch
│  │    └─ If new: git init (bare) + git fetch (+ PR refs)
│  ├─ RevWalk: collect all commits (stops at latestStoredHash if refresh)
│  ├─ Decides IngestionMode: FULL / SMART / ARCHITECTURE
│  ├─ commitBatchService.saveCommitsInBatches()
│  ├─ processDiffsInParallel() → saves CommitFileChanges
│  └─ Fires onCommitsIngested callback
│
▼ (callback triggers two parallel branches)
Branch A: TreeSitterParserService.parseHeadCommit()   ← AST analysis
Branch B: EnrichmentService.ingestRepositoryMetadata() ← GitHub PRs & Issues
│
▼ (both branches complete)
RepositoryService
│  └─ Sets totalCommits, status = COMPLETED, lastAnalyzedAt
│  └─ Saves final Repository row
│
Client polls: GET /api/repositories/{id}/status
└─ Returns { "status": "COMPLETED", "totalCommits": 87423 }
```

---

## 10. Key Design Principles Used in This Module

| Principle | How it's applied here |
|-----------|----------------------|
| **Async processing** | `@Async("taskExecutor")` means the HTTP thread is freed immediately |
| **Idempotency** | Same URL = same folder path, same DB row — safe to call twice |
| **Adaptive behavior** | FULL / SMART / ARCHITECTURE modes handle repos of any size |
| **Incremental updates** | Stop the RevWalk at `latestStoredHash` during refresh |
| **Batch writes** | Commits and file changes are inserted in bulk, not one by one |
| **Parallel processing** | Diff computation splits across CPU cores using `CompletableFuture` |
| **DTO projection** | Internal entities are never directly exposed; mapped to DTOs first |
| **Fail-safe status** | Any uncaught exception flips status to FAILED — never leaves it stuck at PROCESSING |
