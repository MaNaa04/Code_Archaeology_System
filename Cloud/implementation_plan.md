# Disk Elimination Plan — Cloud-Ready Code Archaeology System

## Goal
Eliminate all permanent filesystem dependencies so the application can run on any
cloud platform (Render, Railway, Fly.io, GCP Cloud Run, etc.) using only Supabase
PostgreSQL for persistent storage. The bare Git clone becomes a **temporary scratch
space during ingestion only** — it is deleted as soon as ingestion completes.

---

## What Changes and What Stays the Same

| Layer | Change? | Summary |
|---|---|---|
| Git cloning (JGit) | ✅ Stays | Still clones to ephemeral disk — no other choice |
| Diff text | 🆕 New | Now stored in DB during ingestion |
| File content at HEAD | 🆕 New | Now stored in DB during ingestion |
| Clone deletion | 🆕 New | Deleted immediately after ingestion |
| PR linking (JGit pass) | ♻️ Rewrite | Replace `refs/pull/*` with GitHub API |
| GC.repack | 🗑️ Removed | No point if clone is deleted |
| OnDemandDiffService | ♻️ Rewrite | Read diff_patch from DB |
| JGitPickaxeService | ♻️ Rewrite | SQL full-text search on diff_patch |
| JitFetcherService | ♻️ Rewrite | Read file content from DB |
| `clone_path` column | 🗑️ Deprecated | Kept in DB for backward compat, never used at query time |

---

## Open Questions (Review Before Proceeding)

> [!IMPORTANT]
> **Supabase free tier storage**: The free tier gives 500 MB of PostgreSQL storage.
> Storing `diff_patch TEXT` for every file change in a large repo's history can
> grow significantly. A medium repo (30k commits × avg 5 files × avg 500 bytes per
> patch) = ~75 MB. This is acceptable for most repos on the free tier.
> The existing guardrails (150 KB per file, blocked paths) already limit what gets
> stored and will apply here too.

> [!IMPORTANT]
> **CommitLinkingService Pass 2 replacement**: The current `linkCommitsToPRsLocally`
> reads `refs/pull/*` from the bare repo. The replacement uses the GitHub API:
> `GET /repos/{owner}/{repo}/pulls/{prNumber}/commits` for each unlinked PR.
> This costs 1 API call per unlinked PR. For repos with hundreds of unlinked PRs
> and GitHub's 5000 req/hr limit, this is fine. The existing `GitHubApiClient`
> already handles rate limiting.

---

## Proposed Changes

---

### Phase 1 — Database Schema (Foundation)

All other phases depend on these schema changes being in place first.

#### [MODIFY] CommitFileChange.java

Add a `diff_patch` column to store the raw unified diff text for each changed file.
This is what `OnDemandDiffService` currently computes live from the bare repo, and
what `JGitPickaxeService` scans live from the bare repo.

```java
// Add this field:
@Column(name = "diff_patch", columnDefinition = "TEXT")
private String diffPatch;
```

Flyway migration SQL:
```sql
-- V{next}__add_diff_patch_to_commit_file_changes.sql
ALTER TABLE commit_file_changes ADD COLUMN IF NOT EXISTS diff_patch TEXT;
```

#### [MODIFY] FileEntity.java

Add a `head_content` column to store the raw source code of each file at the
HEAD commit. This is what `JitFetcherService` currently fetches live from the
bare repo (file blob at a given commit hash).

```java
// Add these fields:
@Column(name = "head_content", columnDefinition = "TEXT")
private String headContent;

@Column(name = "head_commit_hash", length = 40)
private String headCommitHash;
```

Flyway migration SQL:
```sql
-- V{next}__add_head_content_to_files.sql
ALTER TABLE files ADD COLUMN IF NOT EXISTS head_content TEXT;
ALTER TABLE files ADD COLUMN IF NOT EXISTS head_commit_hash VARCHAR(40);
```

---

### Phase 2 — Store Diff Patch During Ingestion

#### [MODIFY] GitIngestionService.java

**What changes**: Inside `processDiffsInParallel()`, the `DiffFormatter` already
iterates over every `DiffEntry`. Currently it only captures `linesAdded`,
`linesDeleted`, `oldPath`, `newPath`. We add one step: format the actual patch
text and store it on the `CommitFileChange` entity.

The existing guardrails from `JitFetcherService` (MAX_FILE_SIZE_BYTES = 150KB,
blocked paths like `node_modules`, `.min.js`, etc.) are applied before storing
to avoid bloating the DB with minified/generated files.

**Pseudocode of what changes inside the diff loop:**
```java
// EXISTING: compute edits (lines added/deleted)
EditList edits = df.toFileHeader(diff).toEditList();

// NEW: also format the actual patch text (only for non-blocked, non-huge files)
String patchText = null;
if (!JitFetcherService.isBlockedPath(diff.getNewPath())) {
    try {
        ObjectLoader loader = gitRepo.open(diff.getNewId().toObjectId());
        if (loader.getSize() <= JitFetcherService.MAX_FILE_SIZE_BYTES) {
            ByteArrayOutputStream patchOut = new ByteArrayOutputStream();
            try (DiffFormatter patchDf = new DiffFormatter(patchOut)) {
                patchDf.setRepository(gitRepo);
                patchDf.format(diff);
            }
            patchText = patchOut.toString(StandardCharsets.UTF_8);
        }
    } catch (Exception e) {
        log.debug("Could not capture patch for {}: {}", diff.getNewPath(), e.getMessage());
    }
}
change.setDiffPatch(patchText);
```

No structural changes to the ingestion pipeline — just an extra field populated
inside the existing diff loop.

---

### Phase 3 — Store File Content at HEAD During Ingestion

#### [MODIFY] TreeSitterParserService.java

**What changes**: `parseHeadCommit()` already walks the HEAD tree with `TreeWalk`
and reads every file blob via `ObjectLoader`. It currently only uses the content
to extract function signatures. We add one more thing: save the raw content back
to the corresponding `FileEntity.headContent`.

This is the **only place in the entire codebase** where HEAD file blobs are
already being read — so this is the natural and cheapest place to store them.

**Pseudocode of what changes inside the TreeWalk loop:**
```java
// EXISTING: parse functions from content
String content = new String(loader.getBytes(), StandardCharsets.UTF_8);
List<ParsedFunction> functions = universalAstParser.parse(content, ext);

// NEW: also store the raw content on the FileEntity
FileEntity fileEntity = fileCache.get(path);
if (fileEntity != null && fileEntity.getHeadContent() == null) {
    fileEntity.setHeadContent(content);
    fileEntity.setHeadCommitHash(headHash);
    // batch-update FileEntity rows at end of walk
}
```

A new private method `updateFileContentBatch(List<FileEntity> batch)` will be
added, using `JdbcTemplate.batchUpdate()` (same pattern as the existing `saveBatchNative`).

---

### Phase 4 — Delete Clone After Ingestion

#### [MODIFY] RepositoryService.java

**What changes**: After `GitIngestionService.processRepository()` AND
`TreeSitterParserService.parseHeadCommit()` AND
`CommitLinkingService.linkCommitsToPullRequests()` ALL complete successfully,
add a clone deletion step.

This is already exactly what happens during `RepositoryService.deleteRepository()`
— the same `FileSystemUtils.deleteRecursively(storePath.toFile())` call, just
moved to happen at end of ingestion instead of only on explicit delete.

After deletion, `repo.setClonePath(null)` is called and saved so the DB column
accurately reflects that the clone no longer exists.

```java
// At the very end of the ingestion pipeline, after all enrichment completes:
log.info("Ingestion complete. Deleting temporary clone at {}", clonePath);
FileSystemUtils.deleteRecursively(Path.of(clonePath).toFile());
repo.setClonePath(null);
repositoryRepository.save(repo);
log.info("Clone deleted. System is now fully DB-backed for repo={}", repositoryId);
```

---

### Phase 5 — Remove `softArchiveRepository()` (GC.repack)

#### [MODIFY] EnrichmentService.java

**What changes**: Delete the `softArchiveRepository()` method entirely and remove
the two call sites (`ingestRepositoryMetadata` and `refreshEnrich`).

**Why**: This method calls `GC.repack()` on the bare repo to compress pack files
and save disk space. If the clone is being deleted right after ingestion, this
operation has zero value. It only exists to reduce the size of a clone that was
intended to persist permanently — which is no longer the case.

No replacement needed. This is a pure deletion.

---

### Phase 6 — Rewrite CommitLinkingService Pass 2 (Replace JGit with GitHub API)

#### [MODIFY] CommitLinkingService.java

**What changes**: Replace `linkCommitsToPRsLocally()` (which opens the bare repo
to read `refs/pull/*`) with `linkCommitsToPRsViaApi()` which calls:

```
GET /repos/{owner}/{repo}/pulls/{prNumber}/commits
```

for each unlinked PR. This returns the list of commit SHAs for that PR directly
from the GitHub API. The existing `GitHubApiClient` already makes authenticated
GitHub API calls with retry and rate-limit handling.

#### [MODIFY] GitHubApiClient.java

A new method `fetchCommitsForPR(owner, repo, prNumber)` will be added that calls
the GitHub API and returns a list of commit SHAs belonging to that PR.

**Signature change in CommitLinkingService:**
```java
// OLD signature:
private int linkCommitsToPRsLocally(Long repositoryId, String clonePath, List<PullRequest> unlinkedPrs)

// NEW signature:
private int linkCommitsToPRsViaApi(String owner, String repo, Long repositoryId, List<PullRequest> unlinkedPrs)
```

The `clonePath` parameter is also removed from the public `linkCommitsToPullRequests()`
method. The `EnrichmentService` caller no longer needs to pass it.

---

### Phase 7 — Rewrite OnDemandDiffService (Disk → DB)

#### [MODIFY] OnDemandDiffService.java

**What changes**: Replace the entire `generateDiff()` and `computeDiff()` method
bodies. Instead of opening the bare repo from disk and running `DiffFormatter`
live, read the pre-stored `diff_patch` from `CommitFileChange` rows in the DB.

```java
// NEW generateDiff():
public CommitDiffDTO generateDiff(String commitHash) {
    Commit commit = commitRepository.findByCommitHashWithRepository(commitHash)
            .orElseThrow(() -> new RuntimeException("Commit not found: " + commitHash));

    List<CommitFileChange> changes = commitFileChangeRepository.findByCommit_CommitHash(commitHash);

    List<CommitDiffDTO.FileDiff> fileDiffs = changes.stream()
            .filter(c -> c.getDiffPatch() != null)
            .map(c -> CommitDiffDTO.FileDiff.builder()
                    .oldPath(c.getOldPath())
                    .newPath(c.getNewPath())
                    .changeType(c.getChangeType())
                    .diffContent(c.getDiffPatch())
                    .linesAdded(c.getLinesAdded())
                    .linesDeleted(c.getLinesDeleted())
                    .build())
            .collect(Collectors.toList());

    return CommitDiffDTO.builder()
            .commitHash(commitHash)
            .files(fileDiffs)
            .build();
}
```

All JGit imports (`Git`, `DiffFormatter`, `RevWalk`, `ObjectLoader`) are removed
from this class entirely.

#### [MODIFY] CommitFileChangeRepository.java

Add query method:
```java
List<CommitFileChange> findByCommit_CommitHash(String commitHash);
```

---

### Phase 8 — Rewrite JGitPickaxeService (Disk → DB)

#### [MODIFY] JGitPickaxeService.java

**What changes**: Replace the full `RevWalk` + `DiffFormatter` history scan with
a native SQL query on the `diff_patch` column using PostgreSQL's `ILIKE` operator
for case-insensitive substring matching.

New native query added to `CommitFileChangeRepository`:
```sql
SELECT DISTINCT c.commit_hash, c.commit_message, c.author_name, c.commit_date
FROM commit_file_changes cfc
JOIN commits c ON c.id = cfc.commit_id
WHERE c.repository_id = :repositoryId
  AND cfc.diff_patch ILIKE :searchPattern
  AND (:dateFrom IS NULL OR c.commit_date >= :dateFrom)
  AND (:dateTo   IS NULL OR c.commit_date <= :dateTo)
ORDER BY c.commit_date DESC
LIMIT 50
```

For multiple search strings, the query runs once per string and results are
merged and deduplicated in Java (same as the current per-diff union logic).

All JGit imports and `FileRepositoryBuilder` usage are removed from this class.

---

### Phase 9 — Rewrite JitFetcherService (Disk → DB)

#### [MODIFY] JitFetcherService.java

**What changes**: Replace the `fetchFileContent()` method body. Instead of
opening the bare repo from disk and walking the tree to find a file blob, read
the pre-stored `head_content` from the `FileEntity` in the DB.

```java
// NEW fetchFileContent():
public String fetchFileContent(Long repositoryId, String commitHash, String filePath) {
    if (isBlockedPath(filePath)) return null;

    FileEntity file = fileRepository.findByRepositoryIdAndFilePath(repositoryId, filePath)
            .orElse(null);
    if (file == null || file.getHeadContent() == null) return null;

    return file.getHeadContent();
}
```

> [!NOTE]
> **Accepted limitation**: This change means `JitFetcherService` returns HEAD
> content only, not arbitrary historical commit content. The LLM context builder
> always requests HEAD content for function extraction in practice, so this
> trade-off is acceptable for the cloud deployment goal.

`fetchFunction()` requires no changes — it calls `fetchFileContent()` then
passes the result to `TreeSitterParserService.extractFunction()`, which works
on a plain String with no disk dependency.

All JGit imports (`FileRepositoryBuilder`, `RevWalk`, `TreeWalk`, `ObjectLoader`)
are removed from this class.

#### [MODIFY] FileRepository.java

Add query method:
```java
Optional<FileEntity> findByRepositoryIdAndFilePath(Long repositoryId, String filePath);
```

---

### Phase 10 — Repository Entity Cleanup

#### [MODIFY] Repository.java

**What changes**: The `clone_path` column is kept in the DB schema and the Java
field is kept in the entity (for backward compatibility). After Phase 4, it will
always be `null` after ingestion completes. Any existing code that guards on
`if (repository.getClonePath() == null)` will naturally fall through to graceful
no-op behavior — which is now the correct, expected state.

No field or annotation changes needed. No Flyway migration needed.

---

## Verification Plan

### After Each Phase (During Implementation)
- Build: `./mvnw compile -q` — confirm zero compilation errors before moving on

### After All Phases Complete

#### Automated
- `./mvnw test` — confirm all existing unit tests still pass
- Flyway migrations auto-run on startup and are verified in application logs

#### Manual (Local)
1. Start local stack: `docker-compose up`
2. Submit a small test repo via REST API (e.g., `spring-projects/spring-petclinic`)
3. Confirm in logs:
   ```
   INFO  Ingestion complete. Deleting temporary clone at ...
   INFO  Clone deleted. System is now fully DB-backed for repo=1
   ```
4. Verify `repositories.clone_path` is `NULL` in DB after ingestion
5. Call `GET /api/commits/{hash}/diff` — confirm diff loads from DB (not disk)
6. Call a query endpoint — confirm LLM context assembles without disk access
7. **Critical test**: manually delete the `repos-storage` directory entirely,
   then retry a query — **it must still work perfectly**

#### Cloud Validation
- Deploy to Render/Railway free tier with no persistent volume
- Submit a test repo and confirm full ingestion + queries work

---

## Summary of Files Changed

| File | Type of Change |
|---|---|
| `CommitFileChange.java` | Add `diffPatch` field |
| `FileEntity.java` | Add `headContent`, `headCommitHash` fields |
| `GitIngestionService.java` | Capture and store patch text inside diff loop |
| `TreeSitterParserService.java` | Store `headContent` on `FileEntity` during HEAD walk |
| `RepositoryService.java` | Delete clone after ingestion; set `clonePath = null` |
| `EnrichmentService.java` | Remove `softArchiveRepository()` and its two call sites |
| `CommitLinkingService.java` | Replace JGit Pass 2 with GitHub API call; remove `clonePath` param |
| `GitHubApiClient.java` | Add `fetchCommitsForPR(owner, repo, prNumber)` method |
| `OnDemandDiffService.java` | Full rewrite — DB query instead of JGit |
| `JGitPickaxeService.java` | Full rewrite — SQL `ILIKE` search instead of JGit |
| `JitFetcherService.java` | Full rewrite — DB lookup instead of JGit |
| `CommitFileChangeRepository.java` | Add `findByCommit_CommitHash()` and pickaxe search query |
| `FileRepository.java` | Add `findByRepositoryIdAndFilePath()` query |
| `V{n}__add_diff_patch.sql` | Flyway migration — add `diff_patch TEXT` to `commit_file_changes` |
| `V{n+1}__add_head_content.sql` | Flyway migration — add `head_content TEXT`, `head_commit_hash` to `files` |
