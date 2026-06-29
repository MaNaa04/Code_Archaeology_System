# Module 4 — GitHub Enrichment: Complete Beginner's Guide

> **How the system goes from "we have commits" to "we know WHY those commits exist"**

---

## Table of Contents

1. [What problem does this module solve?](#1-what-problem-does-this-module-solve)
2. [What is the GitHub API and how is it used here?](#2-what-is-the-github-api-and-how-is-it-used-here)
3. [The full enrichment pipeline — step by step](#3-the-full-enrichment-pipeline--step-by-step)
4. [The three commit-to-PR linking strategies](#4-the-three-commit-to-pr-linking-strategies)
5. [How commits are linked to Issues](#5-how-commits-are-linked-to-issues)
6. [Delta Enrichment — why it exists](#6-delta-enrichment--why-it-exists)
7. [Rate limit handling and retry logic](#7-rate-limit-handling-and-retry-logic)
8. [Key classes and their responsibilities](#8-key-classes-and-their-responsibilities)
9. [Entities and tables this module populates](#9-entities-and-tables-this-module-populates)
10. [How this module connects to everything else](#10-how-this-module-connects-to-everything-else)
11. [Beginner questions answered](#11-beginner-questions-answered)

---

## 1. What Problem Does This Module Solve?

### The gap: you have diary entries, but no context

Imagine a crime detective who finds 10,000 handwritten diary pages — dates, locations, and actions recorded minute by minute. But there is no case file, no motive, no victim statement. The detective *knows what happened* but has absolutely no idea *why*.

That was the state of this system after modules 1–3:

- **Module 1** gave us the diary pages (the bare Git clone on disk, and a `repositories` record in PostgreSQL).
- **Module 2** read every page and extracted facts: who wrote it, when, what changed (commits, diffs, file changes).
- **Module 3** slapped a label on each page: BUGFIX, FEATURE, REFACTOR.

But every entry was still an island. The system knew **what** changed, but had no answer for **why**.

### What is a Pull Request and why does it matter?

When a developer finishes a feature, they don't push directly to the main branch. They open a **Pull Request (PR)** on GitHub — a formal proposal that says:

> "Here are my changes. Please review them, discuss them, and merge them when you're happy."

A PR carries enormous context that Git itself **never stores**:
- A human-readable **title** (e.g., "Fix payment gateway crash on empty cart")
- A long **description** explaining the approach, links to docs, screenshots
- A thread of **review comments**: "Why did you do it this way?" → "Because of edge case X"
- The list of every **commit** that was merged as part of this PR
- Whether the PR was **merged** or **closed without merging**
- **When** it was opened and merged

### What is a GitHub Issue and why does it matter?

A GitHub **Issue** is a ticket. It can be a bug report, a feature request, a question, or a task. It carries:
- The full **bug description** from the person who found it
- **User impact**: "This happens to 40% of users on mobile"
- The entire **discussion thread**: proposed solutions, failed attempts, the final answer
- Labels, assignees, and priority markers
- Closing event: which PR or commit finally fixed it

A commit message might say: `fix null pointer`

The linked Issue might say:
> "User reported: app crashes when adding item to cart without being logged in. Stack trace points to `CartService.java:142`. Affects ~3,000 daily users. Regression introduced in v2.1.4."

That is the difference between **what changed** and **why it changed** — and for an AI system that answers questions like "What was the most impactful bug fix last quarter?", that richness is everything.

### The analogy

Think of commits as **meeting minutes** — they record exactly what decisions were made. But without the **agenda** (the Issue) and **pre-meeting discussion** (the PR), the minutes are meaningless in isolation. GitHub Enrichment fetches that agenda and discussion and staples them to the minutes.

### What the system was missing

Without this module:
- A user asks: "What bugs were fixed before the v3.0 release?" — the system can only guess from commit messages.
- A user asks: "Which PR introduced the authentication rewrite?" — no answer possible.
- An AI context builder cannot answer: "What was the business motivation for this change?" — the AI only sees raw code diffs.
- Analytics cannot link bug fixes back to the issues that reported the bugs.

After this module, every commit in the database is connected (where possible) to the PR that carried it and the issues it resolved. The system graduates from being a **Git mirror** to being a **knowledge graph of why code changed**.

---

## 2. What is the GitHub API and How Is It Used Here?

### What is a REST API?

A **REST API** is a way for programs to talk to each other over the internet using standard web addresses (URLs). When you visit `https://api.github.com/repos/torvalds/linux/pulls`, GitHub returns a JSON document listing pull requests. Your browser does this to render web pages; this system does it to extract structured data.

GitHub's API exposes almost everything you can see on the website — repositories, commits, PRs, issues, users, comments — in machine-readable JSON format.

### What is `GitHubApiClient.java` and what is its single responsibility?

[`GitHubApiClient.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/GitHubApiClient.java) is the **network layer** of this module. Its one job is:

> **Talk to GitHub's API, page through the results, handle errors, and return a stream of raw data objects.**

That's it. It does not know what a database is. It does not know what a `Repository` entity is. It receives an owner and repo name, asks GitHub's servers for data, and hands back a stream of DTOs (data transfer objects — plain data containers).

It calls exactly two GitHub endpoints:
- `/repos/{owner}/{repo}/pulls?state=all&per_page=100` — fetches all Pull Requests (open and closed)
- `/repos/{owner}/{repo}/issues?state=all&per_page=100` — fetches all Issues (and PRs, which it then filters out — more on this below)

For delta (incremental) runs it uses:
- `.../pulls?state=all&sort=updated&direction=desc` — sorted newest-first, so it can stop early
- `.../issues?state=all&since={timestamp}` — the GitHub Issues API natively supports a `since` filter

### The GitHub Issues endpoint quirk

GitHub's `/issues` endpoint has a surprising behaviour: **it returns Pull Requests too**. Every PR is technically an issue on GitHub's data model. The `GitHubApiClient` handles this by checking if the returned item has a `pull_request` field:

```java
// In GitHubApiClient.java line 62:
.filter(issue -> issue.getPullRequest() == null)
```

If that field is present, the item is a PR masquerading as an issue — filtered out. This is why `GitHubIssueDto` has a nested `PullRequestInfo` class even though it represents an issue.

### What is WebClient and why is it used?

`WebClient` is Spring's modern HTTP client. The older alternative was `RestTemplate`, which works like this:

1. Your thread sends an HTTP request.
2. Your thread **goes to sleep** waiting for the response.
3. When the response arrives, your thread **wakes up** and continues.

This is fine for one request. But when you need to fetch 50,000 PRs across 500 pages, you'd need 500 sleeping threads. Each thread consumes memory (about 1 MB on a JVM). That is 500 MB just for waiting.

`WebClient` uses a **non-blocking** model. It works more like:

1. Send request. **Don't sleep. Register a callback.**
2. While waiting, the same thread can process other work.
3. When the response arrives, the callback fires and processing continues.

One or two threads can now manage hundreds of concurrent HTTP calls. The system stays responsive under load.

### What does "reactive" mean — simply explained?

Think of a **reactive stream** like a garden hose connected to a tap that you control.

- The **tap** is the GitHub API (it produces data).
- The **hose** is the stream (`Flux<GitHubPullRequestDto>`).
- The **garden** is the database (it consumes data).
- **You** control the flow — you only open the tap as fast as the garden can absorb water.

In code, this pattern is called **backpressure**: the consumer tells the producer "send me one page at a time" and the producer respects that. If the garden is full, the hose stops. No data is lost, no memory overflows.

The key types you'll see:
- `Flux<T>` — a stream of 0 to N items (like a list that arrives over time)
- `Mono<T>` — a stream of exactly 0 or 1 item (like a future/promise)

### What data comes back from GitHub?

**From the PRs endpoint**, each item maps to `GitHubPullRequestDto`:

```java
// GitHubPullRequestDto.java
private Long number;     // PR number: #42
private String title;    // "Fix payment gateway crash"
private String body;     // Long description text
private String state;    // "open" or "closed"
private ZonedDateTime createdAt;  // When PR was opened
private ZonedDateTime mergedAt;   // When PR was merged (null if never)
private ZonedDateTime updatedAt;  // Used for delta filtering
```

**From the Issues endpoint**, each item maps to `GitHubIssueDto`:

```java
// GitHubIssueDto.java
private Long number;     // Issue number: #15
private String title;    // "App crashes on empty cart"
private String body;     // Full bug description
private String state;    // "open" or "closed"
private ZonedDateTime createdAt;
private PullRequestInfo pullRequest;  // Non-null means "I'm actually a PR"
```

---

## 3. The Full Enrichment Pipeline — Step by Step

### When does enrichment start?

Look at [`RepositoryService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java), specifically the `onCommitsIngested` callback:

```java
// RepositoryService.java line 116-139 (simplified)
Runnable onCommitsIngested = () -> {
    // Run AST parse AND enrichment in parallel — commits are now in DB
    CompletableFuture.runAsync(() ->
        treeSitterParserService.parseHeadCommit(...)
    );
    CompletableFuture.runAsync(() ->
        enrichmentService.ingestRepositoryMetadata(owner, repo, repoId)
    );
};

// Ingestion runs first, fires onCommitsIngested when done
gitIngestionService.processRepository(repoUrl, repoId, onCommitsIngested);
```

**Enrichment is triggered as a callback after commits are saved to the database.** It is not a scheduled job. It fires automatically at the end of ingestion. Commits must exist before linking can happen — that ordering is enforced structurally.

### The full pipeline for a new repository

Here is the complete journey through [`EnrichmentService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/EnrichmentService.java):

#### Step 1: Set status → `FETCHING_PRS`

```java
setEnrichmentStatus(internalRepoId, EnrichmentStatus.FETCHING_PRS);
```

This writes `FETCHING_PRS` to the `enrichment_status` column on the `repositories` table. Any client polling this endpoint immediately sees that PR fetching has started.

#### Step 2: Fetch all PRs and save to database

```java
// EnrichmentService.java lines 140-178
Mono<Long> prIngestion = gitHubApiClient.fetchPullRequestsForRepo(owner, repo)
    .map(dto -> PullRequest.builder()
        .prID(dto.getNumber())
        .repository(repoRef)
        .title(dto.getTitle()...)
        .body(dto.getBody()...)
        .state(dto.getState())
        .createdAt(dto.getCreatedAt())
        .mergedAt(dto.getMergedAt())
        .build())
    .buffer(1000)    // Collect 1000 PRs at a time
    .parallel(4)     // Process 4 batches simultaneously
    .flatMap(batch -> Mono.fromCallable(() -> {
        prRepository.saveAll(batch);  // One SQL INSERT per 1000 PRs
        prRepository.flush();
        entityManager.clear();        // Free memory
        return batch.size();
    }))
    ...
```

PRs stream in from the API page by page (100 per page). They accumulate into a buffer of 1000. When the buffer is full, 4 parallel threads flush them to the database in one batch. For a repository with 10,000 PRs, this means 10 batch inserts instead of 10,000 individual inserts — a dramatic speed improvement.

Notice the `\u0000` cleaning: `dto.getTitle().replace("\u0000", "")`. PostgreSQL refuses to store null bytes (the character with code 0). This sanitisation prevents insertion errors when PR titles contain binary data.

#### Step 3: Set status → `FETCHING_ISSUES`, then fetch Issues

After PRs are saved, status moves to `FETCHING_ISSUES` and the same pattern runs for Issues. Both `prIngestion` and `issueIngestion` are reactive chains — they are built in parallel (both start at nearly the same time), and the system waits for both to complete before moving on.

```java
// EnrichmentService.java lines 220-260
Mono.when(prIngestion, issueIngestion)   // Wait for BOTH to finish
    .then(Mono.fromRunnable(() -> {
        setEnrichmentStatus(internalRepoId, EnrichmentStatus.LINKING);
        // Now kick off commit linking...
    }))
```

#### Step 4: Set status → `LINKING`, then run CommitLinkingService

With all PRs and Issues in the database, two linking tasks run in parallel:

```java
CompletableFuture<Void> issueLinking = CompletableFuture.runAsync(
    () -> commitLinkingService.linkCommitsToIssues(internalRepoId), linkingExecutor);

CompletableFuture<Void> prLinking = CompletableFuture.runAsync(
    () -> commitLinkingService.linkCommitsToPullRequests(owner, repo, internalRepoId, clonePath, warnings), linkingExecutor);

CompletableFuture.allOf(issueLinking, prLinking).join();  // Wait for both
```

#### Step 5: Soft Archive (disk compression)

After all linking is done, the system calls `softArchiveRepository()`:

```java
GC gc = new GC((FileRepository) localRepo);
gc.setExpireAgeMillis(Long.MAX_VALUE);  // Never delete anything, just compress
gc.repack();
```

This triggers JGit's garbage collection, which compresses loose Git objects into efficient packfiles. It's like zipping your downloads folder after you've finished using all the files. This can shrink the on-disk clone by 50–70%.

#### Step 6: Set status → `COMPLETED` or `PARTIAL`

If any non-fatal warnings accumulated during the pipeline (e.g., one API page timed out), the status becomes `PARTIAL`. If everything succeeded cleanly, it becomes `COMPLETED`.

The final state of the database after enrichment:
- `pull_requests` table: all PRs for this repository
- `issues` table: all Issues for this repository  
- `commit_pull_requests` table: every commit–PR link discovered
- `commit_issues` table: every commit–issue link discovered
- `repositories.enrichment_status` = `COMPLETED`
- `repositories.pr_count` and `repositories.issue_count` = final counts

---

## 4. The Three Commit-to-PR Linking Strategies

This is handled in [`CommitLinkingService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/CommitLinkingService.java). The system uses two passes:

> **Pass 1: Message-based linking** (covers strategies 1 and 2 below)
> **Pass 2: Local JGit pointer lookup** (strategy 3 below)

Zero GitHub API calls are needed after the initial PR/Issue fetch. Both passes work entirely from data already on disk or in the database.

---

### Strategy 1: Merge Commit Detection

#### What does a merge commit look like?

When GitHub merges a PR using its default "Create a merge commit" button, Git records a special merge commit with this exact message pattern:

```
Merge pull request #123 from username/feature-branch

Add user authentication via OAuth2
```

The first line is always in this exact format — GitHub generates it automatically.

#### How does the system parse it?

```java
// CommitLinkingService.java line 57-58
private static final Pattern MERGE_PR_PATTERN = Pattern.compile(
    "(?i)merge pull request #(\\d+)");
```

This is a **regular expression** (regex) — a pattern-matching language. Breaking it down:
- `(?i)` — case-insensitive (matches "Merge", "merge", "MERGE")
- `merge pull request ` — literal text to match
- `#` — the hash symbol
- `(\\d+)` — **capture group**: one or more digits — this extracts the PR number

Example: `"Merge pull request #123 from alice/login"` → extracts `123`.

#### Why is this the most reliable strategy?

Because the message is **generated by GitHub's infrastructure**, not written by a human. It is always in exactly this format. There is no ambiguity, no typo risk, no variation. If a commit has this message, you can be 100% certain it is the merge commit for PR #123.

---

### Strategy 2: Squash Merge Footer Detection

#### What is a squash merge?

Imagine a developer works on a feature over 3 days and makes 47 small commits:
- "wip"
- "fix typo"
- "actually fix typo"
- "trying a different approach"
- "ok this works now"
- ... (42 more)

Nobody wants to see that noise in the main branch history. GitHub's "Squash and merge" option combines all 47 commits into **one single clean commit**. The main branch gets one commit, but the PR page still shows all 47 for historical reference.

GitHub generates the squash commit message like this:

```
feat: add OAuth2 login (#1234)

* Initial OAuth provider setup
* Add callback handler
* Write integration tests
```

The PR number appears in parentheses at the end of the first line: `(#1234)`.

#### How does the system detect it?

```java
// CommitLinkingService.java line 61-62
private static final Pattern PR_SQUASH_PATTERN = Pattern.compile(
    "\\(#(\\d+)\\)\\s*$", Pattern.MULTILINE);
```

Breaking it down:
- `\\(` — literal opening parenthesis (escaped because `(` has special meaning in regex)
- `#` — the hash symbol
- `(\\d+)` — capture the PR number
- `\\)` — literal closing parenthesis
- `\\s*$` — optional whitespace at end of line (`$` = end of line, with `MULTILINE` flag)

Example: `"feat: add login (#1234)\n\n* Initial setup"` → extracts `1234`.

#### Why is this a separate strategy?

Because squash commits look completely different from merge commits. The pattern `Merge pull request #N` will never appear in a squash commit. Without this second pattern, all squash-merged PRs would be missed.

---

### Strategy 3: Local JGit Pointer Lookup via `refs/pull/`

#### What are Git refs — from zero?

Imagine Git's commit history as a long chain of boxes, each box linked to the previous one. Each box is a commit, identified by a long hash like `a3f9c12d...`.

A **ref** is simply a **name that points to one of those boxes**. Examples:
- `refs/heads/main` → points to the latest commit on the main branch
- `refs/tags/v2.0` → points to the commit tagged as version 2.0

When you clone a GitHub repository with `--mirror` (as Module 1 does for the bare clone), GitHub transfers **all refs** including hidden ones like:
- `refs/pull/42/head` → points to the tip commit of the branch that was opened as PR #42
- `refs/pull/42/merge` → points to the merge commit (if merged)

These refs live on disk inside the `.git` directory of the bare clone. They are not visible in normal `git log` but JGit can read them directly.

#### How does the system use JGit for this?

```java
// CommitLinkingService.java lines 286-321
try (Repository localRepo = Git.open(new File(clonePath)).getRepository()) {
    List<Ref> prRefs = localRepo.getRefDatabase()
        .getRefsByPrefix("refs/pull/");  // Get ALL refs/pull/*/head refs from disk

    for (Ref ref : prRefs) {
        String refName = ref.getName();  // e.g., "refs/pull/13464/head"

        // Strip "refs/pull/" (10 chars), split by "/", take first part = PR number
        String prNumberStr = refName.substring(10).split("/")[0];

        Long prNumber = Long.parseLong(prNumberStr);  // 13464
        PullRequest pr = unlinkedPrById.get(prNumber);  // Is this PR in our DB?
        if (pr == null) continue;

        String commitHash = ref.getObjectId().getName();  // The hash it points to
        Commit commit = commitByHash.get(commitHash);     // Is this commit in our DB?
        if (commit == null) continue;

        // Both exist → create the link!
        buffer.add(CommitPullRequest.builder()
            .commit(commit).pullRequest(pr).build());
    }
}
```

This reads the Git ref database directly from disk. **Zero network calls.** Finishes in milliseconds even for repositories with thousands of PRs.

#### When does this strategy succeed where the others fail?

Consider a PR where the developer used a **rebase and merge** strategy. The individual commits are replayed onto the main branch — their hashes change, and the commit messages are the developer's original messages (e.g., "implement login screen", "add tests"). There is no "Merge pull request" message and no `(#1234)` footer. Message-based linking finds nothing.

But the `refs/pull/42/head` ref still points to the original tip commit hash. If that commit was ingested in Module 2, the JGit lookup links it.

#### Why all three strategies?

| Merge Strategy | Pass 1a (Merge Pattern) | Pass 1b (Squash Pattern) | Pass 2 (JGit Refs) |
|---|---|---|---|
| Default merge commit | ✅ Found | ❌ Wrong format | ✅ Backup |
| Squash and merge | ❌ Wrong format | ✅ Found | ✅ Backup |
| Rebase and merge | ❌ No special message | ❌ No footer | ✅ Found via ref |
| Old commit (pre-PR-refs) | Depends | Depends | ❌ Ref may not exist |

The three strategies complement each other. Pass 2 only runs for PRs that Pass 1 **failed to link**, avoiding redundant work.

---

## 5. How Commits Are Linked to Issues

### What are "closing keywords"?

GitHub has a convention: if a PR body or commit message contains certain magic phrases followed by an issue number, GitHub automatically closes that issue when the PR is merged. The recognised keywords are:

> `closes`, `close`, `closed`, `fixes`, `fix`, `fixed`, `resolves`, `resolve`, `resolved`, `addresses`, `refs`, `references`, `see`

These are called **closing keywords**. Developers use them everywhere — in commit messages, PR titles, PR bodies.

### How does the system parse these?

The system scans **commit messages** (not PR bodies) using this regex:

```java
// CommitLinkingService.java lines 54-55
private static final Pattern CLOSE_KEYWORD_PATTERN = Pattern.compile(
    "(?i)(?:closes?|resolves?|fixes?|addresses?|refs?|references?|see)\\s+#(\\d+)");
```

Breaking it down:
- `(?i)` — case-insensitive
- `(?:closes?|resolves?|fixes?|...)` — non-capturing group matching any keyword (`s?` = optional 's')
- `\\s+` — one or more whitespace characters
- `#(\\d+)` — hash followed by captured digits

### A concrete example

Commit message: `"fix login crash — fixes #42 and refs #55"`

1. Regex finds match 1: `fixes #42` → extracts `42`
2. Regex finds match 2: `refs #55` → extracts `55`
3. The system looks up Issue #42 and Issue #55 in the database
4. Creates `CommitIssue` records: `(commit_id=1001, issue_id=42)` and `(commit_id=1001, issue_id=55)`

### What gets written to the database?

The `commit_issues` table gets a new row:
```sql
INSERT INTO commit_issues (commit_id, issue_id) VALUES (1001, 42);
```

### The `linkCommitsToIssues` algorithm — efficient by design

Rather than making a database query for every commit (which would be catastrophic for repositories with 50,000 commits), the method:

1. **Load all commits once**: `commitRepository.findByRepositoryId(repositoryId)`
2. **Load all issues once**: `issueRepository.findByRepository_Id(repositoryId)`
3. **Build a lookup map** in memory: `Map<Long, Issue> issueByNumber` (issue number → Issue entity)
4. **Load existing links once**: build a `Set<String>` of `"commitId:issueId"` pairs already in DB
5. **Scan commits in memory** — no per-commit database calls, everything in RAM
6. **Batch insert** 500 links at a time

For 50,000 commits and 2,000 issues, this entire operation does **3 database reads** (all commits, all issues, all existing links) and a handful of **batch inserts**. A naïve implementation would do 50,000 reads.

---

## 6. Delta Enrichment — Why It Exists

### The problem with doing everything every time

A popular open-source repository might have 30,000 PRs and 15,000 Issues accumulated over 10 years. Fetching all of them takes minutes and burns hundreds of GitHub API quota tokens.

If the repository is refreshed daily to pick up new commits, re-fetching all 30,000 PRs every day would be:
- Slow (minutes of waiting)
- Wasteful (consuming API tokens for data already in your database)
- Unnecessary (29,950 of those PRs haven't changed)

### What is delta enrichment?

Delta enrichment fetches only the **changes since the last sync**. It is implemented in [`EnrichmentService.refreshEnrich()`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/EnrichmentService.java#L267).

### The `last_metadata_sync` timestamp

V4 migration adds this column:

```sql
-- V4__add_last_metadata_sync.sql
ALTER TABLE repositories
    ADD COLUMN IF NOT EXISTS last_metadata_sync TIMESTAMP;
```

In `RepositoryService.refreshRepository()`, after a refresh completes:

```java
// RepositoryService.java line 418
repo.setLastMetadataSync(LocalDateTime.now());
repositoryRepository.save(repo);
```

This timestamp is set **after** the refresh starts so the next refresh window includes everything that happened during the current one (no gaps).

### How does delta fetching work differently for Issues vs PRs?

**Issues**: GitHub natively supports `?since={timestamp}`:

```java
// GitHubApiClient.java line 73-75
String initialUrl = String.format(
    "/repos/%s/%s/issues?state=all&per_page=100&since=%s",
    owner, repo, sinceIsoTimestamp);
```

GitHub does the filtering server-side. You only get issues updated after the timestamp.

**PRs**: GitHub's `/pulls` endpoint has **no `since` parameter**. The workaround: fetch sorted by `updated_at` descending (newest first), then stop as soon as you hit a PR older than the last sync:

```java
// GitHubApiClient.java line 101-103
return fetchPaginated(initialUrl, GitHubPullRequestDto.class)
    .takeWhile(pr -> pr.getUpdatedAt() != null
               && pr.getUpdatedAt().isAfter(sinceTime));
```

`takeWhile` is like a door that closes the moment the condition becomes false. Since the stream is ordered newest-first, the moment you see a PR older than `sinceTime`, all subsequent PRs will also be older — so you can stop fetching pages entirely.

### Upsert — update if exists, insert if new

During delta enrichment, a PR might already exist in the database (it was fetched in the initial run but its title was updated since). The delta logic handles this:

```java
// EnrichmentService.java lines 290-312 (simplified)
var existingPr = prRepository.findByPrIDAndRepository_Id(dto.getNumber(), internalRepoId);
if (existingPr.isPresent()) {
    // UPDATE existing PR
    PullRequest pr = existingPr.get();
    pr.setTitle(dto.getTitle()...);
    pr.setState(dto.getState());
    pr.setMergedAt(dto.getMergedAt());
    prRepository.flush();
} else {
    // INSERT new PR
    PullRequest newPr = PullRequest.builder()...build();
    prRepository.save(newPr);
}
```

This is called an **upsert** (update + insert). Existing data is refreshed, new data is added.

---

## 7. Rate Limit Handling and Retry Logic

### What is a rate limit?

GitHub allows authenticated API calls at 5,000 requests per hour. If you exceed this, GitHub responds with HTTP status `429 Too Many Requests` (or `403 Forbidden` for some endpoints) and stops serving you until the rate limit resets — typically at the top of the next hour.

Without handling, the system would crash mid-enrichment and leave data in a corrupted partial state.

### What is exponential backoff?

Imagine you knock on your neighbour's door. No answer. You wait 2 seconds, knock again. No answer. Wait 4 seconds, knock again. Wait 8 seconds. 16 seconds. And so on — each wait is **double the previous one**.

This is exponential backoff: wait times grow as `2^(attempt)`. The benefit is that if a server is overwhelmed, you give it increasingly longer recovery time. You also add random **jitter** (a small random variation) so that 1,000 clients who all hit the rate limit at the same time don't all retry at the exact same millisecond.

### How does `GitHubApiClient.java` implement this?

The `withRetry()` method wraps every page fetch:

```java
// GitHubApiClient.java lines 265-321 (simplified)
private <T> Mono<T> withRetry(Mono<T> source, String context) {
    return source.retryWhen(
        Retry.backoff(MAX_RETRIES, INITIAL_BACKOFF)  // 5 retries, start at 2s
             .maxBackoff(MAX_BACKOFF)                 // Never wait more than 60s
             .jitter(0.3)                             // ±30% random variation
             .filter(throwable -> {
                 if (throwable instanceof WebClientResponseException ex) {
                     int status = ex.getStatusCode().value();
                     // Retry on rate-limit (403 / 429)
                     if (status == 403 || status == 429) return true;
                     // Retry on server errors (500, 502, 503, 504)
                     if (status == 500 || status == 502 || status == 503 || status == 504) return true;
                     // Don't retry on other 4xx errors (bad request, 404, etc.)
                     return false;
                 }
                 // Retry on network errors (connection refused, timeout)
                 if (throwable instanceof IOException) return true;
                 return false; // Unknown errors — fail fast
             })
    );
}
```

For rate limits specifically, the system reads the `X-RateLimit-Reset` header GitHub sends back:

```java
// GitHubApiClient.java lines 202-208
long resetEpochSeconds = Long.parseLong(reset);  // "1750000000" → Unix timestamp
long delayMs = (resetEpochSeconds * 1000L) - System.currentTimeMillis() + 1000L;
// Wait exactly until GitHub's rate limit window resets, plus 1 second buffer
return Mono.delay(Duration.ofMillis(delayMs))
           .then(Mono.error(...));  // Signal error so withRetry picks it up
```

The retry schedule for a transient 500 error would be:
- Attempt 1: immediate
- Attempt 2: wait ~2s
- Attempt 3: wait ~4s  
- Attempt 4: wait ~8s
- Attempt 5: wait ~16s
- Attempt 6: wait ~32s → if still failing: throw exception, log, add to `pipelineWarnings`

### What would happen without this retry logic?

A single network hiccup or a 503 from a GitHub server under load would immediately crash the enrichment pipeline, leaving `enrichment_status = FAILED`. The entire PR/Issue dataset for that repository would be empty. The user would need to manually re-trigger a full re-enrichment.

With retries, transient failures are silently recovered. Only truly persistent failures (after 5 retries) result in a `PARTIAL` or `FAILED` state.

---

## 8. Key Classes and Their Responsibilities

### `GitHubApiClient.java` — The Network Layer

**What it does**: Speaks to the GitHub REST API. Manages pagination, rate limits, and retries. Returns reactive streams (`Flux<T>`).

**What it does NOT do**: Touch the database, know about JPA entities, understand business logic.

**Key insight — separation of concerns**: If GitHub changed its pagination format tomorrow, you would only need to modify this one class. Nothing else would know.

| Method | What it does |
|---|---|
| `fetchPullRequestsForRepo()` | Full PR fetch, all pages |
| `fetchIssuesForRepo()` | Full Issue fetch, filters out PR-disguised-as-issues |
| `fetchPullRequestsSince()` | Delta PR fetch, stops early via `takeWhile` |
| `fetchIssuesSince()` | Delta Issue fetch using `?since=` param |
| `fetchPaginated()` | Core pagination loop with 1-page prefetch |
| `fetchPage()` | Single page fetch, parses `Link` header for next URL |
| `withRetry()` | Wraps any Mono with exponential backoff + retry logic |

---

### `EnrichmentService.java` — The Orchestrator

**What it does**: Coordinates the entire enrichment pipeline. Calls `GitHubApiClient` for data, calls `PullRequestRepository`/`IssueRepository` to save it, calls `CommitLinkingService` to link, updates status throughout.

**What it does NOT do**: Know the details of how linking works (delegated to `CommitLinkingService`), know how to talk to GitHub (delegated to `GitHubApiClient`).

| Method | What it does |
|---|---|
| `ingestRepositoryMetadata()` | Full enrichment pipeline for new repositories |
| `refreshEnrich()` | Delta enrichment pipeline for repository refreshes |
| `setEnrichmentStatus()` | Atomically writes status + timestamps to DB |
| `updateCounts()` | Writes `pr_count` and `issue_count` to `repositories` table |
| `completeEnrichment()` | Decides COMPLETED vs PARTIAL based on warnings list |
| `softArchiveRepository()` | Runs JGit GC to compress packfiles after enrichment |
| `extractLinkedIssueNumbers()` | Utility: scans a commit message for issue references |

---

### `CommitLinkingService.java` — The Connector

**What it does**: Takes the PRs and Issues already in the database and figures out which commits belong to which PRs and Issues. It reads from three tables (commits, PRs, issues) and writes to two join tables (commit_pull_requests, commit_issues).

**What it does NOT do**: Call any network APIs, manage status tracking.

| Method | What it does |
|---|---|
| `linkCommitsToIssues()` | Scans all commit messages for issue keywords, writes to commit_issues |
| `linkCommitsToPullRequests()` | Runs Pass 1 (message) then Pass 2 (JGit refs) for PR linking |
| `linkCommitsToPRsByMessage()` | Pass 1: regex-based message scanning |
| `linkCommitsToPRsLocally()` | Pass 2: JGit refs/pull/* lookup |
| `extractPrNumberFromMessage()` | Priority-ordered regex chain for PR number extraction |
| `extractIssueNumbers()` | Multi-match regex for all issue references in a message |

---

### `WebClientConfig.java` — The Shared HTTP Client Factory

**What it does**: Creates one shared, configured `WebClient` bean that `GitHubApiClient` uses.

**Why a shared bean instead of creating one per request?**

Creating a `WebClient` is expensive — it allocates a connection pool, registers IO handlers, configures the Netty event loop. If you created one per request, you'd pay this cost thousands of times per enrichment run and potentially exhaust file descriptors.

A single shared bean means one connection pool (100 connections configured) is reused across all requests for the lifetime of the application.

```java
// WebClientConfig.java key configuration decisions:
ConnectionProvider provider = ConnectionProvider.builder("github-connection-pool")
    .maxConnections(100)         // Pool size: 100 simultaneous connections
    .pendingAcquireMaxCount(-1)  // No limit on queued requests
    .pendingAcquireTimeout(Duration.ofSeconds(45))  // 45s max wait for a connection
    .build();

// Per-request timeouts
.responseTimeout(Duration.ofSeconds(15))  // 15s to receive a response

// Authentication added to every request automatically
.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + githubToken)
// Tell GitHub to skip markdown rendering (faster responses)
.defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github.v3.raw+json")
```

---

## 9. Entities and Tables This Module Populates

### The `pull_requests` Table (V2 migration)

```sql
CREATE TABLE pull_requests (
    pr_id       BIGINT PRIMARY KEY,     -- GitHub's PR number (e.g., 42)
    repository_id BIGINT NOT NULL,      -- Which repo this PR belongs to
    title       TEXT,                   -- "Fix payment gateway crash"
    body        TEXT,                   -- Full PR description (can be very long)
    state       VARCHAR(50),            -- "open" or "closed"
    created_at  TIMESTAMP WITH TIME ZONE,  -- When PR was opened
    merged_at   TIMESTAMP WITH TIME ZONE   -- When PR was merged, NULL if not merged
);
```

**Plain English**: One row per PR. The `pr_id` is GitHub's PR number — it's the number users see in the URL (`github.com/owner/repo/pull/42`). Note that `pr_id` is used as the primary key directly (unlike issues). This is intentional: PR numbers are globally unique within a repository.

**`PullRequest` entity**: Implements `Persistable<Long>` with `isNew() = true`. This is a Hibernate performance trick — telling Hibernate to always use `INSERT` instead of checking first with a `SELECT` (since the PR number IS the id, Hibernate would otherwise assume all saves are updates).

---

### The `issues` Table (V2 migration)

```sql
CREATE TABLE issues (
    id                   BIGSERIAL PRIMARY KEY,        -- Internal surrogate key
    github_issue_number  BIGINT NOT NULL,              -- Issue #42 (repo-scoped)
    repository_id        BIGINT NOT NULL,              -- Which repo
    title                TEXT,                         -- "App crashes on empty cart"
    body                 TEXT,                         -- Full bug report text
    state                VARCHAR(50),                  -- "open" or "closed"
    created_at           TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uk_issues_repo_number UNIQUE (repository_id, github_issue_number)
);
```

**Key distinction from PRs**: Issues use a surrogate `id` (auto-generated) as primary key, NOT the GitHub issue number. Why? Because GitHub issue numbers are **repo-scoped**: Repository A and Repository B can both have an Issue #42. These are two different issues and they cannot share a primary key. The `UNIQUE (repository_id, github_issue_number)` constraint enforces global uniqueness.

---

### The `commit_pull_requests` Table (V3 migration)

```sql
CREATE TABLE commit_pull_requests (
    id         BIGSERIAL PRIMARY KEY,
    commit_id  BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    pr_id      BIGINT NOT NULL REFERENCES pull_requests(pr_id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (commit_id, pr_id)
);
```

**What is a many-to-many relationship?**

One PR can contain many commits (a feature PR might have 15 commits). One commit can technically appear in multiple PRs (rare, but possible if the same commit hash is referenced by two PRs or if a cherry-pick creates linkage). Neither side is "one to one" — hence many-to-many.

A **join table** exists to represent these relationships without duplicating data. Instead of storing the full commit data inside the PR record (which would mean duplicating 15 commits for each PR they appear in), you store just the IDs of the two related records: `(commit_id=1001, pr_id=42)`.

The `UNIQUE (commit_id, pr_id)` constraint ensures you never record the same relationship twice.

---

### The `commit_issues` Table (V3 migration)

```sql
CREATE TABLE commit_issues (
    id         BIGSERIAL PRIMARY KEY,
    commit_id  BIGINT NOT NULL REFERENCES commits(id) ON DELETE CASCADE,
    issue_id   BIGINT NOT NULL REFERENCES issues(id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (commit_id, issue_id)
);
```

Same structure and rationale as `commit_pull_requests`, but connecting commits to issues. Note: `issue_id` references `issues.id` (the surrogate key), not the GitHub issue number.

---

### Enrichment tracking columns on `repositories` (V4 and V5 migrations)

**V4 adds**:
```sql
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS last_metadata_sync TIMESTAMP;
```
Used for delta enrichment: stores the timestamp of the last successful sync. The next refresh fetches only items updated after this point.

**V5 adds**:
```sql
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS enrichment_status      VARCHAR(50) DEFAULT 'PENDING';
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS enrichment_started_at  TIMESTAMP;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS enrichment_completed_at TIMESTAMP;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS pr_count               INTEGER DEFAULT 0;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS issue_count            INTEGER DEFAULT 0;
```

### `EnrichmentStatus` — the state machine

```java
// EnrichmentStatus.java — complete state machine:
PENDING          // Enrichment not yet triggered (default after ingestion starts)
→ FETCHING_PRS   // Currently calling GitHub for PR data
→ FETCHING_ISSUES // PRs saved; now calling GitHub for Issues
→ LINKING        // Both saved; running commit-to-PR/Issue linking
→ COMPLETED      // All steps succeeded; data is complete
→ PARTIAL        // Completed but some data missing (e.g., 1 API page timed out)
→ FAILED         // Fatal error; check logs
```

Any stage can fall to `FAILED` if an unrecoverable error occurs. `PARTIAL` is a soft-failure state — the data is usable, just potentially incomplete.

---

## 10. How This Module Connects to Everything Else

### Depends on (upstream)

**Module 1 (Repository Management)**:
- Provides the `Repository` entity (repoId, clonePath, URL)
- Without `clonePath`, Pass 2 (JGit refs lookup) cannot find the `.git` directory
- Without the parsed GitHub URL (`owner/repo`), the API cannot be called

**Module 2 (Git History Ingestion)**:
- **Commits must exist before linking can happen.** This is enforced by the `onCommitsIngested` callback — enrichment only starts after Module 2 finishes.
- `linkCommitsToIssues()` calls `commitRepository.findByRepositoryId()` — if no commits are there, it skips with a warning.
- The commit hashes in `commits.commit_hash` are what the JGit ref lookup resolves against.

**Module 3 (Commit Classification)**:
- Enrichment does **not** depend on classification. They are independent and can run in any order.
- Classification assigns a `CommitType` to each commit. Enrichment links commits to PRs/Issues. Neither needs the other to function.
- However, they make each other more powerful when combined: a commit classified as `BUGFIX` that also links to Issue #42 titled "Payment crash on mobile" is far more valuable than either data point alone.

### Feeds into (downstream)

**Context Builder / AI (Dev A)**:
- When a user asks "Why was `CartService.java` rewritten?", the Context Builder can now trace:
  - Which commit changed that file → linked to PR #247 → PR body explains "Replaced ArrayList with Redis-backed cache due to memory pressure reported in Issue #198"
  - Issue #198 body contains: "Server OOM crashes every Monday morning, traced to unbounded cart growth"
- Without enrichment, the AI only sees: "commit 3a4f: refactor CartService" — useless.

**Natural Language Query Engine (Dev B)**:
- "What bugs were fixed in the last release?" → query `commit_issues` join `issues` where `issues.state = 'closed'` within the release date range.
- "How many PRs introduced breaking changes?" → scan PR bodies for keywords in `pull_requests.body`.
- Without the `issues` and `pull_requests` tables, these queries cannot be answered.

**Analytics Endpoints**:
- PR merge rate (open vs closed PRs)
- Time-to-merge distribution
- Most active contributors by PR count
- Issues per author / file / time period
- Bug density: which files have the most commits linked to bug issues?

### The big picture

```
Git clone (Module 1)
  → Commits in DB (Module 2)
    → Labels on commits (Module 3)     ← independent of enrichment
    → PRs/Issues in DB (Module 4)      ← enrichment
      → commit_pull_requests (Module 4)
      → commit_issues (Module 4)
        → AI can now answer "why" (Context Builder)
        → NLQ can answer "what bugs" (Query Engine)
        → Analytics can show "which PR" (Dashboards)
```

Enrichment is the **connective tissue** that transforms the system from a Git mirror into a knowledge graph. Without it, the system knows *what* changed. With it, the system knows *why* it changed.

---

## 11. Beginner Questions Answered

### Q: What is the difference between a Pull Request and a commit — aren't they the same thing?

No, they are fundamentally different:

- A **commit** is a snapshot of code changes at a point in time. It lives inside Git, permanently. It has a SHA hash, an author, a timestamp, and a diff.
- A **Pull Request** is a GitHub concept — a request to merge a set of commits from one branch into another. It lives on GitHub's servers, not inside Git itself. It has a title, a description, a discussion thread, reviewers, and an approval/merge workflow.

One PR **contains** many commits (the commits you made on your feature branch). When the PR is merged, those commits are added to the main branch. The PR record stays on GitHub forever as documentation of the decision-making process.

---

### Q: Why does one commit sometimes link to multiple PRs, and one PR link to multiple commits?

- **One PR → many commits**: A developer works on a feature for a week, making 20 commits. All 20 are part of PR #42.
- **One commit → multiple PRs**: Rare, but can happen. If a commit is cherry-picked (copied) into a hotfix branch, it might appear in both PR #42 (the original feature) and PR #55 (the emergency hotfix). Also, in the JGit ref lookup, `refs/pull/N/head` and `refs/pull/N/merge` both point to different commits for the same PR.

The join table (`commit_pull_requests`) represents this many-to-many relationship cleanly. The `UNIQUE (commit_id, pr_id)` constraint prevents the same relationship from being recorded twice.

---

### Q: What happens if the repository is private — can the GitHub API still be called?

Yes, with conditions. The system authenticates to GitHub with a **Personal Access Token (PAT)** configured in `application.yml` as `github.api.token`. This token is added to every request:

```java
// WebClientConfig.java line 55
.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + githubToken)
```

A token with the right scopes (`repo` scope for private repositories) gives the same API access as the token's owner. So if the token belongs to a user with access to the private repository, the API calls succeed exactly as for a public repository.

If the token lacks access, GitHub returns `404 Not Found` (not `403`, to avoid leaking that the repository exists). The `withRetry()` method will not retry on 404 (only retries on 403/429 and 5xx), so the enrichment will fail fast with a clear error message.

---

### Q: Why does the system use WebClient instead of just using HttpURLConnection or Apache HttpClient?

Three reasons:

1. **Non-blocking I/O**: Traditional clients block a thread while waiting for a response. `WebClient` does not. For 500 pages of PRs, you'd need 500 threads with a blocking client — `WebClient` handles them all with 2–4 threads.

2. **Built-in reactive composition**: The `Flux.expand()` pagination loop, `takeWhile()` for early termination, and `buffer()` for batching are all first-class operations in the reactive library. Implementing these with `HttpURLConnection` would require writing hundreds of lines of manual looping, exception handling, and thread management.

3. **Retry as a composable operator**: `retryWhen(Retry.backoff(...))` is one line. In a blocking client, you'd need to manually wrap every request in a `for` loop with `Thread.sleep()` calls.

---

### Q: What does "reactive" WebClient actually buy us here — couldn't this all be done synchronously?

It could, but the cost would be real. For a repository like the Linux kernel (~1M commits, thousands of PRs), a synchronous implementation would:
- Require a thread pool of hundreds of threads just for waiting
- Be fragile: one slow page delays everything downstream
- Have no backpressure: the fetcher would pull data faster than the database can save it, causing memory overflow

The reactive model buys:
- **Backpressure** (`limitRate(1)` and `prefetch(1)` in `fetchPaginated`): the fetcher stays exactly one page ahead of the database — no memory overflow
- **Resource efficiency**: the same JVM thread handles multiple in-flight page requests
- **Composability**: `fetchPaginated` + `buffer` + `parallel` + `flatMap` creates an efficient pipeline in 20 lines

---

### Q: What if GitHub changes its API — how fragile is this module?

Moderately resilient. The `@JsonIgnoreProperties(ignoreUnknown = true)` annotation on both DTOs means GitHub can **add** new fields without breaking anything:

```java
@JsonIgnoreProperties(ignoreUnknown = true)  // Extra fields are silently ignored
public class GitHubPullRequestDto { ... }
```

However, if GitHub **renames** or **removes** existing fields (e.g., renames `number` to `pr_number`), the DTOs would receive `null` values and enrichment would silently save incomplete data. GitHub's v3 REST API has been stable for years, so this is a low-probability risk. The `Accept: application/vnd.github.v3.raw+json` header pins the request to API version 3.

---

### Q: Why store PR body text in the database — isn't it just a description?

The PR body is one of the most valuable pieces of text in the entire system:

- It contains the **technical rationale**: "We switched from HashMap to ConcurrentHashMap because of a race condition in multi-threaded access during peak load."
- It contains **links to external context**: "See the incident report at notion.so/...", "Fixes the issue described in the JIRA ticket PROJ-1234"
- It is the primary source of **closing keywords** that GitHub uses to auto-close issues
- The AI context builder can use it directly as evidence when answering "why was this changed?"

Without the body, you only have the title ("Fix cart race condition") — which is far less informative than a 500-word explanation written by the engineer who diagnosed and fixed it.

Storing full text is cheap (PostgreSQL `TEXT` columns have no practical size limit) and the value for downstream AI is enormous.

---

*End of Module 4 — GitHub Enrichment explanation.*
*Reading time: approximately 40–50 minutes for a beginner.*
*Source files explained in this document:*
- *[GitHubApiClient.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/GitHubApiClient.java)*
- *[EnrichmentService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/EnrichmentService.java)*
- *[CommitLinkingService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/CommitLinkingService.java)*
- *[WebClientConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/WebClientConfig.java)*
- *[PullRequest.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/entity/PullRequest.java)*
- *[Issue.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/entity/Issue.java)*
- *[EnrichmentStatus.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/enums/EnrichmentStatus.java)*
- *[CommitPullRequest.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitPullRequest.java)*
- *[CommitIssue.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitIssue.java)*
- *[V2__create_analysis_tables.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V2__create_analysis_tables.sql)*
- *[V3__create_commit_linking_tables.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V3__create_commit_linking_tables.sql)*
- *[V4__add_last_metadata_sync.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V4__add_last_metadata_sync.sql)*
- *[V5__add_enrichment_tracking.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V5__add_enrichment_tracking.sql)*
