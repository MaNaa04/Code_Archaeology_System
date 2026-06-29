# Module 6 — Context Builder (AI Integration)
### Code Archaeology System — Complete Beginner-Friendly Explanation

> **Reading guide:** Every section builds on the previous one. Read top-to-bottom the first time. After that, each section stands alone as a reference.

---

## Table of Contents

1. [What Problem Does This Module Solve?](#1-what-problem-does-this-module-solve)
2. [The Three Parallel Search Strategies](#2-the-three-parallel-search-strategies)
3. [How Parallel Execution Works](#3-how-parallel-execution-works)
4. [The Scoring Algorithm](#4-the-scoring-algorithm)
5. [JIT Diff Generation](#5-jit-diff-generation)
6. [JIT Function Snippet Extraction](#6-jit-function-snippet-extraction)
7. [Complete End-to-End Flow Walkthrough](#7-complete-end-to-end-flow-walkthrough)
8. [Key Classes and Their Responsibilities](#8-key-classes-and-their-responsibilities)
9. [How This Module Uses Everything Built Before It](#9-how-this-module-uses-everything-built-before-it)
10. [How This Module Connects Forward to Developer B's Work](#10-how-this-module-connects-forward-to-developer-bs-work)
11. [Performance Considerations](#11-performance-considerations)
12. [Beginner Questions Answered](#12-beginner-questions-answered)

---

## 1. What Problem Does This Module Solve?

### 1.1 Why a plain database query can't answer "What caused the recent performance issues in the checkout flow?"

Imagine asking a librarian: *"Find me everything relevant to payment performance bugs."*

If the librarian is naive, they return every book with "payment" anywhere in it — thousands of books. That's useless. A good librarian instead asks: *"Which books have been borrowed recently? Which are tagged 'performance'? Which were shelved near the 'checkout' section?"* Then they hand you the **five most relevant books**.

Your database has thousands of commits. A plain `SELECT * FROM commits WHERE commit_message LIKE '%payment%'` does what the naive librarian does — it returns anything that superficially matches. It gives you no sense of **which commits actually matter**, it doesn't know that a 1500-line change is probably more impactful than a 2-line change, and it doesn't know whether the commit was tied to a real bug report.

The Context Builder is the *intelligent librarian*. It doesn't just search — it **assembles a curated brief**, like a detective preparing evidence before making a case.

### 1.2 What does "context" mean in the context of AI?

An LLM (Large Language Model) like Llama or GPT is a text prediction engine. It has no memory. Every time you ask it something, it only knows what you put in its **context window** — the block of text you send it.

If you send it: *"Why does the payment service keep crashing?"* — it literally has no information. It has no access to your codebase. It will give you a generic guess.

But if you send it:
```
User question: Why does the payment service keep crashing?

Commit abc123 (3 days ago) — "Fix NPE in PaymentProcessor.processRefund() when
  order is null" — Author: Alice — BUGFIX — linked to GitHub Issue #142
  Diff: -if (order.getTotal() > 0)
        +if (order != null && order.getTotal() > 0)

Commit def456 (1 week ago) — "Refactor checkout timeout handling" — REFACTOR
  ...

Function processRefund() at PaymentProcessor.java:
  public void processRefund(Order order) {
    if (order != null && order.getTotal() > 0) { ... }
  }
```

Now the LLM can say: *"Based on commit abc123, there was a NullPointerException bug in `processRefund()` when order was null. This was fixed 3 days ago. The evidence is commit abc123 linked to Issue #142."*

**Context = the carefully selected evidence you give the AI before asking it to reason.**

### 1.3 What would happen if you dumped every commit into the prompt?

A large codebase can have 50,000+ commits. Even if you could fit them all in the context window (you can't — LLMs have a limit, typically 8,000–128,000 tokens), the AI would drown in noise. It would:

- Take 30 seconds to process
- Cost enormous money per API call
- Give worse answers because noise drowns signal

The typical LLM context limit is ~32,000 tokens. One commit with its diff can easily use 500 tokens. That means you can fit at most **64 commits**. The Context Builder picks the **best 15**.

### 1.4 The Detective Analogy

Think of a detective investigating a crime. A good detective doesn't drag every piece of paper from the entire building into the courtroom. They:

1. **Search witness statements** for relevant keywords ("I saw him near the vault") → *like FTS search*
2. **Check the location logs** ("who was in the vault corridor?") → *like Path search*
3. **Examine physical evidence** ("whose fingerprints are on the safe?") → *like Pickaxe search*
4. **Score evidence by value** (a fingerprint is worth more than a rumour) → *like scoring*
5. **Assemble the brief** (top 15 pieces of evidence, not 5,000) → *like the final context package*

The Context Builder is the detective. The user's question is the crime. The commits are the suspects. The final context package is the prosecution brief handed to the AI (the judge).

### 1.5 The API Endpoint

```
POST /api/context/{repositoryId}/build
Body: ContextQuery JSON
```

**What you send (ContextQuery):**
```json
{
  "keywords": ["payment", "null pointer", "crash"],
  "filePaths": ["PaymentService.java", "checkout/"],
  "searchStrings": ["processRefund", "NullPointerException"],
  "dateFrom": "2024-01-01T00:00:00",
  "dateTo": null,
  "directoryBounds": ["src/main/java/payment/"]
}
```

**What you get back (ContextResult):**
```json
{
  "commits": [ /* top 15 ScoredCommit objects */ ],
  "pullRequests": [ /* top 3 linked PRs */ ],
  "totalCandidatesScanned": 87,
  "enrichedCommits": [
    {
      "commit": { /* ScoredCommit */ },
      "diffs": [ /* file-by-file diffs */ ],
      "functions": [ /* extracted function source code */ ]
    }
  ]
}
```

This entire JSON is what gets handed to Developer B, who formats it into a prompt and sends it to the Groq LLM.

---

## 2. The Three Parallel Search Strategies

The module runs three completely different types of searches **at the same time**, then combines their results. Each strategy is good at something the others are not. Together they cover the full space of "things a user might mean."

---

### Strategy 1: FTS — Full Text Search via PostgreSQL `tsvector`

**Code:** [`CommitFtsSearchService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitFtsSearchService.java)

#### What is Full Text Search?

Imagine you have a library of 50,000 commit messages. You want to find commits about "payment crashes."

A naive `LIKE '%payment%'` scan works like reading every single book in the library, one page at a time, looking for the word "payment". It's slow (O(n) for every query) and it doesn't rank results — "payment mentioned once" and "payment-heavy commit" look the same.

**Full Text Search** pre-processes every document into an *index* — a special structure that makes searching O(log n) fast and adds ranking. Think of it like the index at the back of a book — instead of reading every page, you jump straight to "payment: pages 3, 47, 189, 502."

#### What is a `tsvector`?

A `tsvector` is PostgreSQL's representation of a document prepared for full-text searching.

When you store a commit message like:
```
"Fix NullPointerException in PaymentProcessor when order is null"
```

PostgreSQL converts it to a `tsvector`:
```
'fix':1 'nullpointerexception':2 'paymentprocessor':3 'order':5 'null':7
```

Notice what happened:
- Words are **lowercased** and **stemmed** ("crashes" → "crash", "payments" → "payment")
- Common stop words like "in", "when", "is" are **removed** — they add noise, not signal
- Each word gets a **position number** so proximity matters
- This is stored in a dedicated column: `search_vector tsvector` in the `commits` table

A **database trigger** fires on every INSERT or UPDATE to the `commits` table and automatically recomputes `search_vector`. Your code never has to think about it.

A **GIN index** (Generalized Inverted Index) is built on the `search_vector` column. This is what makes searches fast — instead of scanning all 50,000 rows, PostgreSQL jumps directly to the inverted index entries for your search terms.

#### What is a `tsquery`?

A `tsquery` is the *search query* formatted to match against a `tsvector`.

In the code:
```java
plainto_tsquery('english', ?)
```

`plainto_tsquery` takes your raw text (e.g., `"payment null pointer crash"`) and converts it into:
```
'payment' & 'null' & 'pointer' & 'crash'
```

This means: *find commits whose `search_vector` contains all of these stemmed terms.*

#### The `ts_rank` function

The SQL query uses:
```sql
ts_rank(c.search_vector, plainto_tsquery('english', ?)) AS rank
```

`ts_rank` computes a relevance score between 0.0 and 1.0 based on:
- How many times your search terms appear
- Where in the document they appear (title-level appearances score higher)
- How close the terms are to each other

This score becomes the `lexicalScore` field in `ScoredCommit`.

#### What FTS answers well

- "payment refund bug" → finds all commits mentioning payment, refund, and bug
- "authentication timeout" → finds timeout issues in auth code
- Typo-tolerant (PostgreSQL stemming helps: "crashing" finds "crash")

#### What FTS struggles with

- "find every commit that added the function `processRefund`" — FTS only searches commit *messages*, not the code itself. If the commit message doesn't say "processRefund", FTS misses it.
- Exact code token matches — that's Pickaxe's job.

---

### Strategy 2: Path-Based Search

**Code:** [`CommitPathSearchService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitPathSearchService.java)

#### What does "file path search" mean?

The `commit_file_changes` table stores every file that was touched in every commit:

```
commit_id | new_path                                          | change_type
----------|---------------------------------------------------|------------
101       | src/main/java/payment/PaymentProcessor.java       | MODIFY
101       | src/main/java/checkout/CheckoutService.java       | MODIFY
102       | src/main/java/auth/AuthTokenService.java          | ADD
```

Path search answers the question: **"Show me every commit that touched files matching this path pattern."**

#### When does a user's query trigger path search?

The `ContextQuery.filePaths` field is populated by the **Natural Language Query Engine** (Developer B's B2.4). That engine parses the user's plain-English question and extracts file path hints.

For example:
- User says: *"What changed in PaymentService.java recently?"* → `filePaths: ["PaymentService.java"]`
- User says: *"Show me changes in the auth directory"* → `filePaths: ["auth/"]`
- User says: *"Any changes to the checkout flow?"* → `filePaths: ["checkout"]`

#### How does the path matching work?

The SQL uses a `LIKE` condition with wildcards:
```java
args.add("%" + path + "%");
```

So `"PaymentService.java"` becomes `LIKE '%PaymentService.java%'`, which matches:
- `src/main/java/payment/PaymentService.java` ✅
- `com/example/PaymentService.java` ✅
- `test/PaymentServiceTest.java` ✅ (intentional — tests are also relevant!)

#### What does it return?

Path search returns `ScoredCommit` objects — the same data shape as FTS results — ordered by most recent commit date. Note it has **no lexical score** (there's no text-rank equivalent for path matching), so it gets a 0.0 lexical score, which means its ranking is driven entirely by the scoring algorithm's other components (churn, traceability, recency).

#### How does it complement FTS?

FTS finds commits by **what was said** (the commit message). Path search finds commits by **what was touched** (the file paths). These are completely different signals:

- A commit with message `"WIP"` that touched `PaymentProcessor.java` — FTS misses it (terrible message), path search finds it ✅
- A commit with message `"Fix critical payment processing bug"` that touched `Config.xml` — FTS finds it, path search misses it (if user searched for "payment") ✅

Together they have much better recall.

---

### Strategy 3: JGit Pickaxe Search

**Code:** [`JGitPickaxeService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JGitPickaxeService.java)

#### What is the Git Pickaxe feature — from scratch?

In Git, there's a command called `git log -S "someString"`. This is called the **pickaxe** (because it "picks" through the rock of code to find specific strings).

It doesn't search commit messages. It searches **the actual content of every diff** — every line of code that was added or removed.

`git log -S "processRefund"` answers: **"Find every commit that added OR removed the exact string `processRefund` in any file."**

This is the most powerful search of the three. It can find:
- When a function was first introduced (`+processRefund` added)
- When it was removed (`-processRefund` deleted)
- When it was renamed (both appear in the same commit)
- When a specific constant, class name, or variable was changed

#### What does it actually do under the hood?

For each commit in history (starting from HEAD going backwards):
1. Get the diff between this commit and its parent
2. Scan every line of the diff looking for your search string
3. If found → include this commit in results

This is inherently serial — you cannot parallelise it without pre-indexing — and it reads actual file content from the Git object store on disk. That's why it's expensive.

#### Why can't FTS and path search do this?

- FTS only indexes `commit_message`, not code content
- Path search only knows which files changed, not what the content changes were

Pickaxe is the only strategy that knows: *"The exact token `processRefund` appeared or disappeared in the codebase in this commit."*

#### How does `JGitPickaxeService.java` implement this without shell commands?

Instead of running `git log -S "term"` as a shell process, it uses the **JGit library** — a pure-Java Git implementation. Here's the step-by-step:

```java
// 1. Open the bare Git repository from disk
Repository gitRepo = new FileRepositoryBuilder().setGitDir(repoDir).readEnvironment().build();

// 2. Create a RevWalk — JGit's commit graph traversal engine
RevWalk revWalk = new RevWalk(gitRepo);

// 3. Start from HEAD, walk backwards through history
ObjectId head = gitRepo.resolve("HEAD");
revWalk.markStart(revWalk.parseCommit(head));

// 4. Apply optional date filters (ContextQuery.dateFrom/dateTo)
revWalk.setRevFilter(CommitTimeRevFilter.after(someDate));

// 5. For each commit:
for (RevCommit commit : revWalk) {
    if (cancelled.get()) break; // ← early exit check!
    
    // 6. Get the diff between this commit and its parent
    RevCommit parent = revWalk.parseCommit(commit.getParent(0).getId());
    List<DiffEntry> diffs = df.scan(parent.getTree(), commit.getTree());
    
    // 7. For each changed file, render the diff text
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    contentDf.format(diff);
    String diffText = out.toString(UTF_8);
    
    // 8. Check if any of our search strings appear in the diff text
    for (String searchStr : searchStrings) {
        if (diffText.contains(searchStr)) {
            results.add(mapCommitToScored(commit));
            break;
        }
    }
}
```

No shell, no process spawning. Pure Java reading directly from the Git object database.

#### The "early exit optimization"

This is the key performance trick. The Pickaxe search runs **concurrently** with FTS and path search. However, those two finish much faster (they're database queries with indexes). 

As soon as FTS and path search both complete, the system evaluates: *"Do I already have enough high-confidence results?"*

If yes, it sets `pickaxeCancelled.set(true)` — an `AtomicBoolean` flag that the Pickaxe loop checks on every iteration:
```java
if (cancelled.get() || Thread.currentThread().isInterrupted()) break;
```

The Pickaxe search immediately stops its expensive disk traversal and returns whatever it has so far (could be empty). This is exactly what `CompletableFuture.cancel(true)` and the flag check achieve.

---

## 3. How Parallel Execution Works

### 3.1 What does "concurrent" actually mean?

Your computer has multiple CPU cores. "Concurrent" means multiple tasks are running **simultaneously** on different cores — not one after the other, but truly at the same time.

In Java, the way to make something run on a different thread (like a separate "worker") is to submit it to a thread pool.

### 3.2 What Java concurrency primitives does `ContextBuilderService.java` use?

The key class is `CompletableFuture` — Java's standard tool for async, non-blocking operations.

```java
// Launch FTS on a thread pool thread — returns immediately, doesn't wait
CompletableFuture<List<ScoredCommit>> ftsFuture = CompletableFuture.supplyAsync(() -> {
    log.info("[Thread-FTS] Executing ts_rank search...");
    return ftsSearch.search(repositoryId, query.getKeywords());
});

// Launch path search on another thread — also returns immediately
CompletableFuture<List<ScoredCommit>> pathFuture = CompletableFuture.supplyAsync(() -> {
    log.info("[Thread-Path] Querying for file paths...");
    return pathSearch.search(repositoryId, query.getFilePaths());
});

// Launch Pickaxe on a third thread — also non-blocking
AtomicBoolean pickaxeCancelled = new AtomicBoolean(false);
CompletableFuture<List<ScoredCommit>> pickaxeFuture = CompletableFuture.supplyAsync(() -> {
    return pickaxeSearch.search(repositoryId, query.getSearchStrings(), query, pickaxeCancelled);
});
```

`supplyAsync` tells Java: *"Submit this lambda to the ForkJoinPool (Spring's default shared thread pool), and give me back a Future I can use to get the result later."*

All three `supplyAsync` calls return **immediately**. The three searches are now running simultaneously in the background.

### 3.3 The early exit wiring

```java
// This callback fires as soon as BOTH fts AND path are done
CompletableFuture.allOf(ftsFuture, pathFuture).thenRun(() -> {
    List<ScoredCommit> ftsResults = ftsFuture.join();
    List<ScoredCommit> pathResults = pathFuture.join();
    if (scoringService.isHighConfidence(ftsResults, pathResults)) {
        pickaxeCancelled.set(true);     // signal Pickaxe to stop
        pickaxeFuture.cancel(true);     // interrupt the thread
        log.info("Early exit: Pickaxe cancelled (Postgres results sufficient)");
    }
});
```

`CompletableFuture.allOf(...).thenRun(...)` means: *"When both futures complete, run this callback."* The callback checks `isHighConfidence`:

```java
public boolean isHighConfidence(List<ScoredCommit> fts, List<ScoredCommit> path) {
    if (fts.isEmpty() && path.isEmpty()) return false;
    double topScore = Stream.concat(fts.stream(), path.stream())
            .mapToDouble(ScoredCommit::getLexicalScore)
            .max().orElse(0);
    int totalResults = fts.size() + path.size();
    return topScore > 0.3 && totalResults >= 10; // ← the confidence threshold
}
```

**High confidence = top FTS rank > 0.3 AND at least 10 total results.** If that's met, Pickaxe is cancelled.

### 3.4 Collecting all results

```java
List<ScoredCommit> all = new ArrayList<>();
all.addAll(ftsFuture.join());          // blocks until FTS is done (already done by now)
all.addAll(pathFuture.join());         // same
try {
    all.addAll(pickaxeFuture.get(2, TimeUnit.SECONDS)); // wait max 2 seconds for Pickaxe
} catch (CancellationException | TimeoutException e) {
    log.info("Pickaxe skipped or timed out");
} catch (Exception e) {
    log.warn("Pickaxe search error: {}", e.getMessage());
}
```

The 2-second timeout is a safety net. If Pickaxe takes longer than 2 seconds (common on large repos), the system simply proceeds without its results — it won't hold up the whole response.

### 3.5 Why does parallelism matter — the numbers

If the three searches took:
- FTS: 80ms  
- Path: 50ms  
- Pickaxe: 1500ms (early exit triggers after FTS+Path finish)

**Sequential:** 80 + 50 + 1500 = **1,630ms**  
**Parallel with early exit:** max(80, 50) + ~10ms cancellation overhead = **~90ms**

The improvement is **18×** in the best case (when early exit triggers). Even without early exit:
**Sequential:** 1,630ms  
**Parallel (Pickaxe capped at 2s):** **~2,000ms worst case**, but FTS+path results are available at ~80ms, so the user isn't waiting for the Pickaxe to dribble in.

---

## 4. The Scoring Algorithm

**Code:** [`ContextScoringService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextScoringService.java)

After the three searches return, the combined pool of candidates could contain duplicates (the same commit found by both FTS and path search) and unranked commits. The scoring engine:

1. **Deduplicates** by commit hash (keeping the highest lexical score)
2. **Computes four scoring components** for each unique commit
3. **Combines them into one total score**
4. **Sorts descending and takes the top 15**
5. **Extracts top 3 linked PRs**

### 4.1 Deduplication

```java
Map<String, ScoredCommit> deduped = new LinkedHashMap<>();
for (ScoredCommit sc : candidates) {
    deduped.merge(sc.getCommitHash(), sc, (existing, incoming) -> {
        existing.setLexicalScore(Math.max(existing.getLexicalScore(), incoming.getLexicalScore()));
        if (incoming.isHasLinkedPR()) existing.setHasLinkedPR(true);
        if (incoming.isHasLinkedIssue()) existing.setHasLinkedIssue(true);
        // ... merge linesAdded/linesDeleted
        return existing;
    });
}
```

If FTS found commit `abc123` with lexicalScore=0.4, and Path search also found it with lexicalScore=0.0, the merged result keeps lexicalScore=0.4 and also picks up the hasLinkedPR flag if either source had it. This is **additive merging**, not overwriting — the commit gets the *best* of all metadata from all sources.

### 4.2 Component 1: Lexical Score

**What it measures:** How well the commit message matches the user's query, as scored by PostgreSQL's `ts_rank`.

**Range:** 0.0 to 1.0 (PostgreSQL FTS rank)

**Multiplied by 10** in the final formula to give it meaningful weight relative to other components.

**Analogy:** A detective's confidence that the witness statement directly matches the crime.

```java
// From CommitFtsSearchService — PostgreSQL computes this
ts_rank(c.search_vector, plainto_tsquery('english', ?)) AS rank
// → stored as sc.lexicalScore

// In scoring
double lexical = sc.getLexicalScore() * 10.0;
```

Commits found by Path search or Pickaxe (not FTS) get `lexicalScore = 0.0`, so they're scored purely on the other three components.

### 4.3 Component 2: Impact Score (Churn)

**What it measures:** How much code changed in this commit — the "weight" of the change.

**Formula:**
```java
double churn = sc.getLinesAdded() + sc.getLinesDeleted();
sc.setImpactScore(Math.log1p(churn) * 2.0);
```

**Why `Math.log1p`?** (logarithm of (1 + churn))

Raw churn is extremely variable: commit A changes 5 lines, commit B changes 5,000 lines. If you use raw churn, the 5,000-line commit would completely dominate. Logarithm *compresses* this range:
- `log(1 + 5)` = 1.79 → impactScore = 3.58
- `log(1 + 500)` = 6.22 → impactScore = 12.44
- `log(1 + 5000)` = 8.52 → impactScore = 17.0

So a massive commit scores only ~5× more than a tiny one, not 1000×. This is intentional — you don't want a 10,000-line commit to always win regardless of relevance.

**Why does high churn suggest higher relevance?**

A commit that changed 800 lines in `PaymentProcessor.java` was a *significant* change to that file. It's more likely to have introduced the bug you're hunting than a 2-line spelling fix in a comment. Churn correlates with "importance of change."

### 4.4 Component 3: Traceability Boost

**What it measures:** Whether this commit is linked to a PR or GitHub Issue.

**Formula:**
```java
private static final double TRACEABILITY_BOOST = 15.0;

if (sc.isHasLinkedPR() || sc.isHasLinkedIssue()) {
    sc.setTraceabilityBoost(TRACEABILITY_BOOST); // flat +15.0
}
```

**Why does traceability matter?**

A commit linked to a GitHub Issue has *context*. Someone filed a bug report, described the problem, maybe discussed causes and repro steps. That discussion is **human-level documentation** of why the code changed.

A commit without any linked Issue or PR is an anonymous change — it might be important or might be a typo fix. The AI can't tell without reading all the code.

The +15.0 boost is deliberately large — enough to push a low-text-relevance commit above a high-text-relevance but context-free commit. The system is saying: *"A commit that we know is linked to a real bug report is almost always more valuable for understanding the codebase than one that just happens to mention the right words."*

**Why is it a flat boost rather than proportional?**

Because "linked to a PR" is binary — either it is or it isn't. There's no way to say Issue #142 is 2.5× more important than Issue #89. All Issues and PRs get the same flat boost. The quality of the Issue body still matters indirectly, because that text will be included in the final context and the AI will reason about it.

### 4.5 Component 4: Recency Multiplier

**What it measures:** How old the commit is.

**Formula:**
```java
private static final double RECENCY_BASE = 1.05;

long monthsAgo = ChronoUnit.MONTHS.between(sc.getCommitDate(), now);
sc.setRecencyMultiplier(Math.pow(RECENCY_BASE, -monthsAgo));
```

This is **exponential decay**: `1.05^(-monthsAgo)`.

| Age | Formula | Recency Multiplier |
|-----|---------|-------------------|
| 0 months ago | 1.05^0 | **1.00** |
| 1 month ago | 1.05^(-1) | **0.952** |
| 6 months ago | 1.05^(-6) | **0.746** |
| 12 months ago | 1.05^(-12) | **0.557** |
| 24 months ago | 1.05^(-24) | **0.310** |
| 36 months ago | 1.05^(-36) | **0.173** |

The decay is *slow* (base 1.05) — a commit from 12 months ago still gets 55.7% of the recency multiplier of a brand-new commit. A base of 1.05 was chosen deliberately to avoid throwing away old commits entirely. A bug introduced 2 years ago might still be the root cause of today's problem.

**Why does recency matter at all?** Because users asking "why does the payment service keep crashing?" are almost certainly interested in **recent** changes. A commit from 5 years ago that happened to change `PaymentProcessor.java` is less likely to be the culprit than one from last week. The recency multiplier reflects this without completely hiding old commits.

### 4.6 The Final Formula

```java
sc.setTotalScore(
    sc.getLexicalScore() * 10.0    // text relevance (0-10)
    + sc.getImpactScore()          // log(churn) * 2 (0-17ish)
    + sc.getTraceabilityBoost()    // 0 or 15
    + sc.getRecencyMultiplier()    // 0.1 to 1.0
);
```

### 4.7 Concrete Example

Let's score a commit:

**Commit: "Fix NPE in PaymentProcessor when order is null" (2 weeks ago)**
- FTS found it → `lexicalScore = 0.68`
- Lines added: 3, lines deleted: 1 → `churn = 4`
- Linked to GitHub Issue #142 → `hasLinkedIssue = true`
- 0.5 months ago (≈2 weeks) → `recencyMultiplier = 1.05^(-0.5) ≈ 0.976`

| Component | Calculation | Value |
|-----------|------------|-------|
| Lexical | 0.68 × 10 | **6.80** |
| Impact | log(1+4) × 2 = 1.609 × 2 | **3.22** |
| Traceability | linked Issue → +15 | **15.00** |
| Recency | 1.05^(-0.5) | **0.976** |
| **Total** | 6.80 + 3.22 + 15.00 + 0.976 | **≈ 26.0** |

Compare to a competing commit: **"Update config values" (3 months ago)**
- Not found by FTS → `lexicalScore = 0.0`
- Lines added: 800, lines deleted: 0 → `churn = 800`
- No linked PR or Issue
- 3 months ago → `recencyMultiplier = 1.05^(-3) ≈ 0.863`

| Component | Calculation | Value |
|-----------|------------|-------|
| Lexical | 0 × 10 | **0.0** |
| Impact | log(801) × 2 = 6.686 × 2 | **13.37** |
| Traceability | none | **0.0** |
| Recency | 1.05^(-3) | **0.863** |
| **Total** | 0 + 13.37 + 0 + 0.863 | **≈ 14.2** |

The NPE-fix commit (26.0) beats the giant config update (14.2) — which is exactly right. The NPE fix is directly relevant to the user's question, traceable to a real bug report, and recent. The config update is large but has no relevance signal.

### 4.8 Why mathematical scoring beats "just return top FTS results"

FTS ranks purely by text relevance. But text relevance has blind spots:
- A commit with a terrible message ("WIP fix") that actually fixed the NPE would rank near zero in FTS
- A commit with a great message ("Comprehensive payment service analysis and improvements") that only changed comments would rank high in FTS

The four-component scoring system builds a **richer signal**. It combines what was said (FTS), what was touched (path), what exact code changed (pickaxe), how much changed (churn), whether there's documented context (traceability), and how old it is (recency). This multi-signal approach is far more robust than any single dimension.

---

## 5. JIT Diff Generation

**Code:** [`OnDemandDiffService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java)

### 5.1 Why aren't full diffs stored in the database upfront?

Module 2 (Git History Ingestion) stored *metadata* about file changes:
- Which files changed (in `commit_file_changes`)
- How many lines were added/deleted (in `commits.lines_added`, `commits.lines_deleted`)

But it did **not** store the actual diff text (the `+`/`-` lines of what code changed). Why?

**Storage cost.** A typical diff for a large commit could be 50KB of text. With 50,000 commits, that's 2.5 GB of raw diff text in the database. That's enormous, especially when 99.9% of queries only need a handful of commits' diffs. Storing all diffs upfront to use 0.1% of them would be wildly wasteful.

**JIT = Just-In-Time = generate it only when needed.** This is the same philosophy as JIT compilation in Java — don't pay the cost until someone actually needs it.

### 5.2 When does JIT diff generation trigger?

After scoring selects the top 15 commits, the system generates diffs for those 15 commits on-demand. Only 15 diffs, not 50,000.

### 5.3 How does `OnDemandDiffService.java` generate a diff?

```java
// 1. Find the Commit entity and its Repository (clone path) from DB
Commit commit = commitRepository.findByCommitHashWithRepository(commitHash).orElseThrow(...);
Repository repository = commit.getRepository();
Path clonePath = Path.of(repository.getClonePath());

// 2. Open the bare Git repo using JGit
Git git = Git.open(clonePath.toFile());

// 3. Walk to the commit and its parent
RevCommit revCommit = revWalk.parseCommit(commitId);
RevCommit parent = revWalk.parseCommit(revCommit.getParent(0).getId());

// 4. Get the list of changed files between parent tree and commit tree
DiffFormatter diffFormatter = new DiffFormatter(...);
List<DiffEntry> diffs = diffFormatter.scan(parent.getTree(), revCommit.getTree());

// 5. For each changed file:
//    - Apply GUARDRAILS (skip node_modules, skip files > 150KB, skip minified files)
//    - Render the actual unified diff text (the +/- lines)
ByteArrayOutputStream out = new ByteArrayOutputStream();
contentFormatter.format(diff);
String diffContent = out.toString(UTF_8);

// 6. Count lines added/deleted from the diff text
for (String line : diffContent.split("\n")) {
    if (line.startsWith("+") && !line.startsWith("+++")) linesAdded++;
    else if (line.startsWith("-") && !line.startsWith("---")) linesDeleted++;
}
```

The three **guardrails** that protect the system from generating useless or dangerous diffs:
- **Path blocklist:** Skip `node_modules/`, `.min.js`, `.class`, `.jar`, `vendor/`, etc. These are binary/generated files that contain no meaningful AI context.
- **Size guardrail:** Skip files > 150,000 bytes. A 150KB file would bloat the AI context window.
- **Heuristic (minification) guardrail:** Check the first 100 lines — if any line is > 1,000 characters, it's probably a minified file. Skip it.

### 5.4 Is JIT generation slow?

Yes — disk I/O is slower than database queries. But consider:
- You're generating diffs for only **15** commits, not thousands
- Those 15 commits are the most relevant ones — the user genuinely needs their diffs
- The generation runs in **parallel** via Java's parallel streams:
  ```java
  result.getCommits().parallelStream().map(sc -> {
      CommitDiffDTO diff = onDemandDiffService.generateDiff(sc.getCommitHash());
      // ...
  })
  ```
  So 15 diffs are generated simultaneously across thread pool workers

A realistic estimate: each diff takes 20-100ms. In parallel: wall-clock time ≈ the slowest one, say 100ms total. Compared to not having the diff at all, this is well worth it — the AI absolutely needs to see the actual code changes, not just the commit message.

---

## 6. JIT Function Snippet Extraction

**Code:** [`JitFetcherService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JitFetcherService.java)  
**Code:** [`UniversalAstParser.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/UniversalAstParser.java)

### 6.1 Why extract function snippets at all?

A diff shows you *what changed* in line-by-line format:
```diff
-  if (order.getTotal() > 0) {
+  if (order != null && order.getTotal() > 0) {
```

This is useful, but the AI also needs to understand the **surrounding function** — what is `processRefund` trying to do? What parameters does it take? What does the whole method look like after the fix? A diff without surrounding context is like reading a sentence with the subject removed.

Function snippets give the AI the **complete, current state** of relevant functions — not just the changed lines, but the whole function body.

### 6.2 The two-step process: Why not just use Module 5's stored data?

Module 5 (AST Parsing) stored `function_entities` — a table of function names, their start/end lines, and which files/commits they appear in. This was pre-computed during ingestion.

**Step 1: Use stored metadata to know what function to find.**  
The `function_entities` table tells you: *"In file `PaymentProcessor.java` at commit `abc123`, there's a function named `processRefund` starting at line 45."*

**Step 2: Use JGit to get the actual live content at that commit.**  
Rather than storing the full source of every function in the database (which would be enormous), the system retrieves the file content directly from the Git object store at query time.

Here's why this two-step approach is correct:
- Storing full function bodies in DB: **too much space** (every function in every version of every file)
- Only using DB metadata: you can't get the actual code without going to Git
- Only using JGit without DB metadata: you'd have to parse every file to find every function — no targeted retrieval

DB metadata tells you *where* to look. JGit fetches *what* is there. Together they're both fast and complete.

### 6.3 How `JitFetcherService.java` fetches file content

```java
public String fetchFileContent(Long repositoryId, String commitHash, String filePath) {
    // 1. Guard: skip blocked paths
    if (isBlockedPath(filePath)) return null;
    
    // 2. Open bare Git repo
    Repository gitRepo = new FileRepositoryBuilder().setGitDir(repoDir).readEnvironment().build();
    
    // 3. Resolve the commit hash to a Git object
    ObjectId commitId = gitRepo.resolve(commitHash);
    RevCommit commit = revWalk.parseCommit(commitId);
    
    // 4. Walk the commit's file tree to find the specific file
    TreeWalk treeWalk = TreeWalk.forPath(gitRepo, filePath, commit.getTree());
    
    // 5. Load the file object
    ObjectLoader loader = gitRepo.open(treeWalk.getObjectId(0));
    
    // 6. Apply size and minification guardrails
    if (loader.getSize() > MAX_FILE_SIZE_BYTES) return null;
    
    // 7. Return the raw file content as a string
    return new String(loader.getBytes(), StandardCharsets.UTF_8);
}
```

Notice: `TreeWalk.forPath()` is a direct lookup — it's not scanning all files. Given a commit tree and a file path, JGit goes directly to the right object. This is O(log n) where n is the number of files in the commit, not O(n).

### 6.4 How functions are extracted from the file content

Once `fetchFileContent` returns the full file as a string, `UniversalAstParser.parse(content, ext)` runs TreeSitter on it:

```java
List<ParsedFunction> parsed = universalAstParser.parse(content, ext);
```

TreeSitter parses the source code into a syntax tree and walks it, collecting every function/method definition it finds. For each one it returns:
- `name` — the function name
- `signature` — the function signature (everything before the `{`)
- `startLine` / `endLine` — line numbers
- `bodyText` — the **complete function source code** including the body

Each `ParsedFunction` becomes a `FunctionSnippet` in the final result:
```java
functionSnippets.add(ContextResult.FunctionSnippet.builder()
    .filePath(path)
    .functionName(fn.getName())
    .sourceCode(fn.getBodyText())  // ← complete function source
    .build());
```

### 6.5 What does this look like in the final context?

```json
{
  "functions": [
    {
      "filePath": "src/main/java/payment/PaymentProcessor.java",
      "functionName": "processRefund",
      "sourceCode": "public void processRefund(Order order) {\n    if (order != null && order.getTotal() > 0) {\n        refundGateway.execute(order.getId(), order.getTotal());\n    }\n}"
    }
  ]
}
```

The AI receives this and can now reason: *"The function `processRefund` checks for null before accessing `order.getTotal()`. This matches the fix in commit abc123."*

---

## 7. Complete End-to-End Flow Walkthrough

**User question:** *"Why does the payment service keep having null pointer errors?"*

---

### Step 1: Request hits the API

```
POST /api/context/42/build
Content-Type: application/json

{
  "keywords": ["payment", "null pointer", "error"],
  "filePaths": ["PaymentService.java", "PaymentProcessor.java"],
  "searchStrings": ["NullPointerException", "null pointer"],
  "dateFrom": null,
  "dateTo": null,
  "directoryBounds": []
}
```

The `ContextQuery` JSON body contains pre-parsed inputs. In this demo, assume the Natural Language Query Engine (Developer B) has already extracted keywords, file paths, and search strings from the plain-English question.

---

### Step 2: `ContextBuilderService.buildContext()` is called

```java
public ContextResult buildContext(Long repositoryId, ContextQuery query) {
    long start = System.currentTimeMillis();
    // Three futures launched simultaneously...
```

The service is injected with all six collaborators:
- `CommitFtsSearchService` (FTS)
- `CommitPathSearchService` (path)
- `JGitPickaxeService` (pickaxe)
- `ContextScoringService` (scoring)
- `OnDemandDiffService` (JIT diffs)
- `JitFetcherService` + `UniversalAstParser` (JIT function snippets)

---

### Step 3: Three searches launch in parallel

**Thread A — FTS:**
Executes:
```sql
SELECT ..., ts_rank(c.search_vector, plainto_tsquery('english', 'payment null pointer error'))
FROM commits c
WHERE c.repository_id = 42
  AND c.search_vector @@ plainto_tsquery('english', 'payment null pointer error')
ORDER BY rank DESC
LIMIT 50
```
Uses the GIN index → finishes in ~80ms
Returns: 23 commits ranked by text relevance

**Thread B — Path:**
Executes:
```sql
SELECT DISTINCT c.id, ...
FROM commits c
JOIN commit_file_changes cfc ON c.id = cfc.commit_id
WHERE c.repository_id = 42
  AND (cfc.new_path LIKE '%PaymentService.java%' 
       OR cfc.new_path LIKE '%PaymentProcessor.java%')
ORDER BY c.commit_date DESC
LIMIT 50
```
Finishes in ~50ms
Returns: 34 commits that touched those files

**Thread C — Pickaxe:**
Opens the bare Git repo at `~/.code-archaeology/repos-storage/abc123/`
Walks commits from HEAD backwards, checking every diff for `"NullPointerException"` or `"null pointer"` in the actual code changes.

---

### Step 4: Early exit check

After ~80ms (when FTS and Path both complete):
- FTS returned 23 commits, top lexicalScore = 0.71
- Path returned 34 commits

`isHighConfidence(fts=23, path=34)`:
- `topScore (0.71) > 0.3` ✅
- `totalResults (23+34=57) >= 10` ✅
→ **High confidence! Pickaxe cancelled.**

`pickaxeCancelled.set(true)` is set. On Pickaxe's next loop iteration:
```java
if (cancelled.get() || Thread.currentThread().isInterrupted()) break;
```
→ Pickaxe stops immediately. It had found 3 commits so far before cancellation.

---

### Step 5: Results pooled

```java
List<ScoredCommit> all = new ArrayList<>();
all.addAll(ftsResults);     // 23 commits
all.addAll(pathResults);    // 34 commits (some may overlap with fts)
all.addAll(pickaxeResults); // 3 commits (what pickaxe found before cancel)
// Total pool: 60 candidates (before deduplication)
```

---

### Step 6: Scoring runs

`scoringService.scoreAndCut(42, all)`:

1. Deduplicate by commit hash: pool of 60 → ~44 unique commits (16 were found by both FTS and path)
2. For each of 44 commits, compute `totalScore`
3. Sort descending, take top 15
4. Extract top 3 PRs linked to those 15 commits

**Which commits bubble to the top?**

The winner is likely: `"Fix NPE in PaymentProcessor.processRefund() when order is null"` (2 weeks ago):
- High FTS rank (message directly mentions "null", "payment", "error")
- Found by path search (touched `PaymentProcessor.java`)
- Linked to Issue #142 → +15 traceability boost
- Recent → high recency multiplier

Total score ≈ 26+. Strongly in first place.

---

### Step 7: JIT diff generation

For each of the 15 selected commits, `OnDemandDiffService.generateDiff(commitHash)` is called in parallel:

```java
result.getCommits().parallelStream().map(sc -> {
    CommitDiffDTO diff = onDemandDiffService.generateDiff(sc.getCommitHash());
    // ...
})
```

For the NPE-fix commit, the diff looks like:
```diff
--- a/src/main/java/payment/PaymentProcessor.java
+++ b/src/main/java/payment/PaymentProcessor.java
@@ -43,7 +43,7 @@
     public void processRefund(Order order) {
-        if (order.getTotal() > 0) {
+        if (order != null && order.getTotal() > 0) {
             refundGateway.execute(order.getId(), order.getTotal());
         }
     }
```

Guardrails check: `PaymentProcessor.java` passes all three guardrails (not blocked, < 150KB, not minified). Diff is generated. ✅

---

### Step 8: JIT function snippet extraction

For each file touched by each top commit, `jitFetcherService.fetchFileContent()` retrieves the file at that commit hash, then `universalAstParser.parse()` extracts all functions.

For `PaymentProcessor.java` at commit `abc123`:
- TreeSitter parses it, finds `processRefund`, `initiatePayment`, `validateCard`, etc.
- All functions are extracted as `FunctionSnippet` objects

---

### Step 9: Final context assembly

The `ContextResult` object now contains:

```
commits: [15 ScoredCommit objects with scores]
pullRequests: [up to 3 PR objects with title + body]
totalCandidatesScanned: 44
enrichedCommits: [
  {
    commit: { hash, message, author, date, scores, hasLinkedIssue=true },
    diffs: [
      { oldPath: "...", newPath: "...", changeType: "MODIFY",
        diffContent: "--- a/...\n+++ b/...\n@@...",
        linesAdded: 1, linesDeleted: 1 }
    ],
    functions: [
      { filePath: "...PaymentProcessor.java",
        functionName: "processRefund",
        sourceCode: "public void processRefund(Order order) { ... }" }
    ]
  },
  ... (14 more)
]
```

---

### Step 10: Response returned

`ContextController` returns this as JSON:
```java
return ResponseEntity.ok(contextBuilderService.buildContext(repositoryId, query));
```

The log line printed:
```
Context built in 312ms — 44 candidates → 15 selected, 15 enriched
```

Developer B's **Groq API Integration** (B2.1) receives this `ContextResult`, formats it into a human-readable prompt, and sends it to the Groq LLM (Llama 70B). The LLM generates a natural-language explanation. Developer B's SSE controller streams it back to the user word by word.

---

## 8. Key Classes and Their Responsibilities

| Class | File | Responsibility |
|-------|------|---------------|
| [`ContextController`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/controller/ContextController.java) | `context/controller/` | Exposes `POST /api/context/{id}/build`. Thin HTTP layer — delegates all logic to `ContextBuilderService`. |
| [`ContextBuilderService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextBuilderService.java) | `context/service/` | **Orchestrator.** Launches three `CompletableFuture` workers, wires the early-exit cancellation, collects results, calls scoring, then orchestrates JIT enrichment via parallel stream. |
| [`CommitFtsSearchService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitFtsSearchService.java) | `context/service/` | Executes the PostgreSQL `tsvector` / `ts_rank` query. Returns up to 50 `ScoredCommit` objects with `lexicalScore` populated. |
| [`CommitPathSearchService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitPathSearchService.java) | `context/service/` | JOINs `commits` and `commit_file_changes`, applies `LIKE %path%` filters. Returns up to 50 commits ordered by recency. `lexicalScore = 0`. |
| [`JGitPickaxeService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JGitPickaxeService.java) | `context/service/` | Opens the bare Git repo, walks commits via `RevWalk`, renders each diff, does `.contains(searchStr)` check. Respects `AtomicBoolean cancelled` for early exit. Optional `dateFrom`/`dateTo` filtering via `CommitTimeRevFilter`. |
| [`ContextScoringService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextScoringService.java) | `context/service/` | Deduplicates candidates, computes all four score components, sorts descending, cuts to top 15. Also handles `isHighConfidence()` (early exit trigger) and `extractTopPRs()` (pulls PR metadata from DB for linked commits). |
| [`OnDemandDiffService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java) | `repository/service/` | JIT diff generator. Given a commit hash, opens the bare Git repo, computes `parent→commit` diff using `DiffFormatter`, applies three guardrails, returns `CommitDiffDTO` with file-by-file diff text. |
| [`JitFetcherService`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JitFetcherService.java) | `context/service/` | Fetches the raw content of a specific file at a specific commit using `TreeWalk.forPath()`. Applies size and minification guardrails. Also wraps `TreeSitterParserService.extractFunction()` for targeted function extraction. |
| [`UniversalAstParser`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/UniversalAstParser.java) | `analysis/ast/` | Multi-language TreeSitter parser. Given file content + extension, walks the syntax tree and extracts all function definitions as `ParsedFunction` objects. Supports Java, Python, JS, TS, Go, C/C++, C#, Ruby, PHP. |
| [`ContextQuery`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/dto/ContextQuery.java) | `context/dto/` | Input DTO. Contains `keywords`, `filePaths`, `searchStrings`, `dateFrom`, `dateTo`, `directoryBounds`. |
| [`ContextResult`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/dto/ContextResult.java) | `context/dto/` | Output DTO. Contains `commits` (top 15 scored), `pullRequests` (top 3), `totalCandidatesScanned`, `enrichedCommits` (commits + diffs + function snippets). |
| [`ScoredCommit`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/dto/ScoredCommit.java) | `context/dto/` | Represents one commit candidate with all scoring fields: `lexicalScore`, `impactScore`, `traceabilityBoost`, `recencyMultiplier`, `totalScore`. Also carries `hasLinkedPR`, `hasLinkedIssue`. |
| [`ScoredPullRequest`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/dto/ScoredPullRequest.java) | `context/dto/` | A PR's `prId`, `title`, `body`, `state` — enough for the LLM to understand why the PR existed. |

---

## 9. How This Module Uses Everything Built Before It

This is the payoff. Every previous module contributed pieces. The Context Builder is where they all converge.

```
Module 1 ──────────────────────────────┐
Module 2 ──────────────────────────────┤
Module 3 ──────────────────────────────┼──→  Context Builder  ──→  AI Prompt
Module 4 ──────────────────────────────┤
Module 5 ──────────────────────────────┘
```

### Module 1 — Repository Management

**What it provides:**
- `clone_path` on the `repositories` table — the path on disk where the bare Git clone lives

**How Context Builder uses it:**
Both `JGitPickaxeService` and `JitFetcherService` do:
```java
com.codearcheology.repository.entity.Repository dbRepo =
    repositoryRepository.findById(repositoryId).orElse(null);
File repoDir = new File(dbRepo.getClonePath());
```

Without Module 1's repository management (the clone on disk), Pickaxe search and JIT fetching cannot work at all. The disk clone is the physical foundation that all Git-level operations depend on.

Also: `repository.name` and `repository.url` will be included in the final prompt sent to Groq, giving the LLM basic context about which project it's analyzing.

### Module 2 — Git History Ingestion

**What it provides:**
- `commits` table — every commit's hash, message, author, date, classification, lines added/deleted
- `commit_file_changes` table — which files changed in each commit
- `search_vector` column (tsvector) on `commits` — pre-built FTS index

**How Context Builder uses it:**
- `CommitFtsSearchService` queries `commits.search_vector` — **without Module 2, there are no commits to search**
- `CommitPathSearchService` JOINs `commits` and `commit_file_changes` — **without Module 2, the join table is empty**
- `ContextScoringService` reads `lines_added` and `lines_deleted` from `commits` to compute `impactScore` — **without Module 2's churn data, every commit would score 0 for impact**
- `OnDemandDiffService` uses `commitRepository.findByCommitHashWithRepository(commitHash)` to find the repo's clone path — **without Module 2's commit records, the diff service can't find the commit**

Module 2 is the single largest contributor. Without it, none of the three search strategies would have any data to work with.

### Module 3 — Commit Classification

**What it provides:**
- `classification` column on `commits`: `BUGFIX`, `FEATURE`, `REFACTOR`, `DOCS`, `TEST`, `CHORE`, `UNKNOWN`

**How Context Builder uses it:**
Currently the classification is included in `ScoredCommit` metadata and passed through to the `ContextResult`. The LLM receives this information and can reason about it: *"Commit abc123 is classified as BUGFIX, which strongly suggests it addressed a real bug."*

**Future potential (not yet implemented):** A future enhancement could add classification-based filtering — e.g., when the user asks "show me bug fixes in payment," the scoring could give an extra boost to commits classified as `BUGFIX`. Module 3 planted this capability in the data; the Context Builder just needs to read it.

### Module 4 — GitHub Enrichment

**What it provides:**
- `pull_requests` table — PR titles, bodies, state
- `commit_pull_requests` junction table — links commits to PRs
- `issues` table (via `commit_issues`) — issues linked to commits
- `has_pr` / `has_issue` flags queryable per-commit

**How Context Builder uses it:**

**In FTS and Path search SQL:**
```sql
EXISTS(SELECT 1 FROM commit_pull_requests cpr WHERE cpr.commit_id = c.id) AS has_pr,
EXISTS(SELECT 1 FROM commit_issues ci WHERE ci.commit_id = c.id) AS has_issue
```
These `EXISTS` subqueries efficiently detect traceability without loading all PR data.

**In scoring:**
```java
if (sc.isHasLinkedPR() || sc.isHasLinkedIssue()) {
    sc.setTraceabilityBoost(TRACEABILITY_BOOST); // +15
}
```
Without Module 4's enrichment, every commit would have `hasLinkedPR = false`, `hasLinkedIssue = false`, and the traceability boost would never fire. The scoring formula would be missing its most powerful signal.

**In extractTopPRs:**
```java
SELECT pr.pr_id, pr.title, pr.body, pr.state
FROM pull_requests pr
JOIN commit_pull_requests cpr ON pr.pr_id = cpr.pr_id
WHERE cpr.commit_id IN (...)
```
The PR body often contains a detailed description of the bug, the root cause analysis, screenshots, or test cases. This text is included in `ContextResult.pullRequests` and sent to the LLM as rich human-written context.

### Module 5 — AST Parsing

**What it provides:**
- `function_entities` table — function names, file paths, line ranges for every function across all commits
- `commit_function_changes` table — which functions changed in each commit
- `UniversalAstParser` component — reusable TreeSitter parser for 10 languages

**How Context Builder uses it:**

**`UniversalAstParser` is directly injected into `ContextBuilderService`:**
```java
private final UniversalAstParser universalAstParser;
```

In the JIT enrichment loop:
```java
List<ParsedFunction> parsed = universalAstParser.parse(content, ext);
for (ParsedFunction fn : parsed) {
    functionSnippets.add(ContextResult.FunctionSnippet.builder()
        .filePath(path)
        .functionName(fn.getName())
        .sourceCode(fn.getBodyText())
        .build());
}
```

Module 5's AST parsing capability is **re-used at query time** — not just during ingestion. Without Module 5 building `UniversalAstParser`, the Context Builder could not extract function snippets. The final context would contain only diffs (raw `+`/`-` lines), not the clean, complete function bodies that help the LLM reason.

---

> [!IMPORTANT]
> **The Context Builder is the payoff of the entire architecture.** Every preceding module existed to fill the database with structured knowledge. Module 1 created the Git clone on disk that Pickaxe and JIT fetching need. Module 2 filled the tables that FTS and path search need. Module 3 added classification metadata. Module 4 connected commits to human-written PR/Issue context. Module 5 built the AST parser now repurposed at query time. Remove any one of these modules and the Context Builder becomes meaningfully weaker. Remove all five and it does nothing.

---

## 10. How This Module Connects Forward to Developer B's Work

The Context Builder is the bridge between Developer A's world (raw data, structured storage) and Developer B's world (AI, streaming, caching). Here's every connection.

### 10.1 What's in the context package?

The `ContextResult` JSON contains:
1. **`commits`** — 15 `ScoredCommit` objects with all scoring metadata
2. **`pullRequests`** — up to 3 `ScoredPullRequest` objects with full PR body text
3. **`totalCandidatesScanned`** — audit field (how many commits were evaluated)
4. **`enrichedCommits`** — 15 `CommitContext` objects, each with:
   - The `ScoredCommit`
   - File diffs (unified diff format)
   - Function snippets (complete function source code)

This is a **self-contained intelligence package** — everything an LLM needs to answer questions about the codebase without accessing any database or Git repo directly.

### 10.2 B2.4 — Natural Language Query Engine

This module is the *upstream producer* of `ContextQuery`. 

Dev B's Natural Language Query Engine takes the user's plain-English question:
```
"Why does the payment service keep having null pointer errors?"
```

And parses it into:
```json
{
  "keywords": ["payment", "null pointer", "error"],
  "filePaths": ["PaymentService", "PaymentProcessor"],
  "searchStrings": ["NullPointerException", "processPayment"],
  "dateFrom": null,
  "directoryBounds": []
}
```

This `ContextQuery` is what gets POSTed to `ContextBuilderService.buildContext()`. Without B2.4, someone would have to manually craft the `ContextQuery` JSON — which defeats the purpose of the system being a natural language interface.

### 10.3 B2.1 — Groq API Integration

This module is the *downstream consumer* of `ContextResult`.

Dev B's `GroqApiClient` takes the `ContextResult` and formats it into a prompt like:
```
You are a code archaeology assistant. Analyze the following repository evidence.

Repository: payment-service (github.com/company/payment-service)

Top Commits:
1. [BUGFIX] abc123 — "Fix NPE in PaymentProcessor when order is null" (2 weeks ago, Alice)
   Linked to Issue #142
   +1/-1 lines in PaymentProcessor.java

Diffs:
[file: PaymentProcessor.java]
-  if (order.getTotal() > 0) {
+  if (order != null && order.getTotal() > 0) {

Functions:
[processRefund @ PaymentProcessor.java]
public void processRefund(Order order) {
    if (order != null && order.getTotal() > 0) { ... }
}

Pull Requests:
[PR #87 - MERGED] "Fix recurring NPE in checkout flow"
  Reported by QA: processRefund crashes when cart is abandoned mid-session.
  Root cause: OrderService returns null for abandoned orders.

User Question: Why does the payment service keep having null pointer errors?
```

This prompt is sent to Groq's Llama 70B model. The LLM reads the evidence and generates a precise, codebase-aware answer.

### 10.4 B2.8 — Hotspot Integration

Dev B will add hotspot data to the context. "Hotspots" are the files that are changed most frequently across the repository — indicating high churn, technical debt, or critical complexity.

The Hotspot Service (already existing) returns something like:
```
Top Hotspot Files:
1. PaymentProcessor.java — changed in 47 commits (most changed file)
2. CheckoutController.java — changed in 38 commits
3. AuthTokenService.java — changed in 31 commits
```

This gets injected into the prompt alongside the commit evidence. The LLM can now say: *"PaymentProcessor.java is the most-changed file in the entire repo — it's a hotspot that likely accumulates technical debt, which may explain the recurring null pointer issues."*

The Context Builder currently leaves a natural slot for this: the `ContextResult` could gain a `hotspots` field that Dev B's enhancement adds.

### 10.5 B2.7 — Redis Caching

Dev B will cache the **final AI response** in Redis, keyed by a SHA256 hash of the query:
```
key: query:{sha256(repositoryId + userQuestion)}
value: "Based on commit abc123, the null pointer error was caused by..."
TTL: 30 days
```

**Why cache the final AI response rather than the `ContextResult`?**

Because the same question asked twice about the same repo at the same point in time will produce the same `ContextResult` (assuming no new commits) and therefore the same LLM response. Caching the final text response is:
1. **Simpler** — one Redis GET/SET
2. **Faster** — skip both context building AND the Groq API call (~2-3 seconds total)
3. **More meaningful** — the answer is what the user sees, not the intermediate context

**Hotspot cache:** Dev B will also cache `hotspots:{repoId}` for 6 hours — since hotspot calculation is expensive (it needs to count commits per file across the entire history) but hotspot rankings don't change minute-by-minute.

### 10.6 B2.2 — Kafka Query Processing Pipeline

Dev B wraps the entire context-building + LLM-calling pipeline in Kafka message passing:

```
User HTTP Request
    → SSE Controller (B2.3)
    → Publishes to Kafka topic: query.requests
    → AI Processing Worker consumes the message
    → Calls Natural Language Query Engine (B2.4)
    → Calls ContextBuilderService (this module!)
    → Sends ContextResult to Groq (B2.1)
    → Publishes AI response to Kafka topic: query.responses
    → SSE Controller streams it to the user
```

**Why async/Kafka?** Context building can take 300ms-2000ms. If this runs synchronously, the user's HTTP connection must be held open and the server thread is blocked. With Kafka:
- The HTTP request returns immediately with a session ID
- Processing happens in background workers
- Results stream back via SSE

This also enables horizontal scaling — multiple AI worker pods can consume from `query.requests` simultaneously, handling many concurrent user queries.

### 10.7 B2.3 — SSE Streaming

Server-Sent Events (SSE) allows the server to push data to the browser progressively. Instead of the user waiting 5 seconds for the full LLM response:

```
"Analyzing repository..."    ← SSE event 1
"Found 15 relevant commits..." ← SSE event 2
"Based on commit abc123..."   ← SSE event 3 (starts streaming LLM tokens)
"...the null pointer occurs when order is null..."  ← event 4
```

The Context Builder's role in SSE: it runs **before** the LLM call, so its output is ready when the LLM starts generating. The LLM's token stream is what actually gets sent as SSE events — but the quality of those tokens entirely depends on the quality of the context package the Context Builder assembled.

---

## 11. Performance Considerations

### 11.1 Why is the Context Builder potentially the slowest operation?

It combines:
1. **Database queries** (FTS, path) — fast, 50-150ms each
2. **Disk I/O** (Pickaxe) — potentially 500ms-3000ms on large repos
3. **More database queries** (scoring, PR extraction) — fast, 10-30ms
4. **More disk I/O** (JIT diffs × 15) — 20-100ms each
5. **TreeSitter parsing** (JIT function extraction × 15 files) — 5-50ms each

In the worst case (no early exit, large repo, 15 complex commits): **3-5 seconds total**.

### 11.2 How does parallel search reduce latency?

Without parallelism: 150ms (FTS) + 100ms (Path) + 2000ms (Pickaxe) = **2,250ms just for search**.

With parallelism: `max(150, 100, 2000)` = **2,000ms** — small saving without early exit.

**With early exit:**
- FTS and Path finish in ~150ms
- Early exit triggers → Pickaxe cancelled
- Search phase total: **~150ms** → **15× faster** than sequential without exit.

### 11.3 How does JIT generation add latency and why is it still worth it?

15 diffs generated in parallel: ~50-150ms wall-clock (slowest file determines total).
15 files parsed by TreeSitter in parallel: ~50-200ms wall-clock.

Total JIT overhead: ~200-400ms additional.

**Worth it because:** Without diffs and function snippets, the LLM only sees commit messages. With them, it sees the actual code changes — the difference between:
- *"Commit abc123 fixed a payment bug"* (shallow, uncommitted)
- *"Here is the exact line of code that was null-checked, and here is the full function that was fixed"* (actionable, precise)

The LLM's answer quality improves dramatically with the actual code. 400ms is a small price.

### 11.4 What does Redis caching buy?

Once a question has been answered for a repo, the next time anyone asks the same (or very similar) question, Redis returns the cached LLM response in **~1ms** — compared to the **2-5 second** full context-build + LLM-call pipeline.

**Cache hit rate:** For a team of developers repeatedly asking questions about the same repo, questions like "what are the most common bugs?" or "who owns the payment service?" will get repeated frequently. A 30-day TTL is generous enough to cover typical question repetition cycles in a team setting. Estimated hit rate in active use: **40-70%** for repositories used daily by a team.

---

## 12. Beginner Questions Answered

### Q1: What is the difference between search and context building — aren't they the same thing?

**No.** Search finds matching documents. Context building **curates, scores, enriches, and packages** those documents into a precise bundle designed for AI consumption.

Google Search is just search — it returns 10 blue links. A research assistant who reads those 10 articles and writes you a 2-page summary with the most important points highlighted is doing context building.

The three search strategies in this module are the *finding* step. Scoring, JIT diffs, and function snippet extraction are the *curating and enriching* steps. Together they constitute context building.

### Q2: Why run three different searches instead of just one really good one?

Because no single search strategy is best at everything:

| Strategy | Fast? | Finds by message? | Finds by file? | Finds by code content? |
|----------|-------|------------------|----------------|----------------------|
| FTS | ✅ | ✅ | ❌ | ❌ |
| Path | ✅ | ❌ | ✅ | ❌ |
| Pickaxe | ❌ | ❌ | Partial | ✅ |

A question like "what changed in PaymentService related to null handling?" needs all three:
- FTS finds commits mentioning "null" in their message
- Path finds commits that touched `PaymentService`
- Pickaxe finds commits where `null` actually appeared in the code diff

Any single strategy would miss a significant portion of relevant commits.

### Q3: What is a tsvector and why can't PostgreSQL just use LIKE '%payment%' for full text search?

`LIKE '%payment%'` has two fatal problems:

**Speed:** It scans every single row, every character. With 50,000 commits, that's 50,000 string scans per query. No index can help with a leading wildcard `%`. At scale, this takes seconds.

**Intelligence:** It matches the literal string "payment" only. It would miss:
- "payments" (plural)
- "paying" (verb form)
- "paid" (past tense)
- Commits where "payment" appears 20 times vs. once — they look identical

A `tsvector` pre-processes text into a searchable index of *stemmed word positions*. PostgreSQL's GIN index on `tsvector` allows searching in O(log n) regardless of table size. And `ts_rank` gives you a meaningful relevance score. `LIKE` gives you a boolean match with no ranking.

### Q4: Why does the scoring algorithm need a recency multiplier — wouldn't the most relevant commit always win regardless of age?

Not necessarily. Consider:

- Commit A: 3 years ago — "Complete rewrite of payment processing architecture" — FTS rank 0.9 (extremely relevant text)
- Commit B: 1 week ago — "Fix NPE when order amount is zero" — FTS rank 0.6 (moderately relevant)

Without recency: Commit A wins every time. But when a user asks "why is the payment service crashing *now*?", Commit A from 3 years ago is almost certainly not the cause — the recent Commit B is far more actionable.

The recency multiplier uses exponential decay (slow decay with base 1.05) so old commits don't vanish, but recent ones get a meaningful edge.

### Q5: What is the maximum number of commits that go into a final context package — is there a limit?

**15 commits.** This is hardcoded in `ContextScoringService`:
```java
private static final int MAX_COMMITS = 15;
```

Why 15? It's a balance:
- Too few (5): may miss important commits, AI has insufficient evidence
- Too many (50): the context becomes enormous, pushing the LLM's context window to its limit and increasing noise

15 commits × their diffs + function snippets typically produces a context package of ~8,000-20,000 tokens — well within the 32,768-token limit of the Llama 70B model used via Groq.

### Q6: What happens if all three searches return zero results?

`ContextBuilderService` combines the results (`all = []`) and calls `scoringService.scoreAndCut(repositoryId, [])`.

In `scoreAndCut`:
- Deduplication of empty list → empty map
- No commits to score
- `sorted` = empty list
- `topPRs` = empty list (no commit IDs to look up PRs for)

`ContextResult` is returned with:
```json
{
  "commits": [],
  "pullRequests": [],
  "totalCandidatesScanned": 0,
  "enrichedCommits": []
}
```

Developer B's prompt builder receives this empty package and can generate a message like: *"No relevant commits were found for your query. Try rephrasing or broadening your question."*

### Q7: Why is Pickaxe the most expensive search — what is it actually doing that makes it slow?

**FTS and Path** query PostgreSQL. PostgreSQL has your 50,000 commits indexed. An index lookup is O(log n). PostgreSQL returns your 50 results in 50-150ms regardless of repo size.

**Pickaxe** cannot use a database index, because no database index exists over the *actual content of Git diffs*. It must:

1. Open the Git object store on disk
2. For every commit from HEAD backwards:
   a. Load the parent commit's tree object from disk
   b. Load the current commit's tree object from disk
   c. Diff the two trees (may read many file blobs from disk)
   d. Format the diff as text
   e. String-scan the diff text for your search string
3. Repeat for every commit until MAX_RESULTS or cancellation

On a repository with 10,000 commits, that's potentially 10,000 disk reads of Git object files. Even with OS-level disk caching, this takes 500ms-3000ms. There's no way to pre-index "all strings that ever appeared in any diff" without a dedicated search engine like Elasticsearch — which this system doesn't use (keeping it simple).

This is why the early exit optimization exists: let the fast strategies (FTS, Path) go first, and only run Pickaxe if they come up short.

### Q8: If the same question is asked twice about the same repo, does the system do all the work twice?

**Currently, yes** — in this module. `ContextBuilderService` has no caching. Every call does the full three-search + score + JIT pipeline.

**That's where Developer B's Redis Cache (B2.7) comes in.** Dev B will cache the **final AI response** (not the intermediate `ContextResult`) keyed on `sha256(repositoryId + question)`.

On the second call for the same question:
1. SSE Controller hashes the question
2. Redis lookup → **cache hit** → return cached LLM response immediately
3. `ContextBuilderService.buildContext()` is **never called**

Response time drops from ~2-5 seconds to **~1ms**.

So while the Context Builder itself doesn't cache, it is *designed to be cached* — its output (the `ContextResult`) is deterministic for the same question + same data, making it a perfect candidate for Redis caching at the layer above it.

---

*This document was generated for the Code Archaeology System codebase. Cross-reference with the actual source files linked throughout using the file:// links.*
