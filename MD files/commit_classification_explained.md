# Module 3: Commit Classification — A Complete Explanation

> **Who this is for**: You understand basic Java, REST APIs, PostgreSQL, and have already studied the Repository Management and Git History Ingestion modules. You have not worked with text classification, the Conventional Commit standard, or Redis caching before.

---

## Table of Contents

1. [What Problem Does This Module Solve?](#1-what-problem-does-this-module-solve)
2. [The Seven Commit Types](#2-the-seven-commit-types)
3. [The Conventional Commit Standard](#3-the-conventional-commit-standard)
4. [The Keyword Fallback Strategy](#4-the-keyword-fallback-strategy)
5. [The Full Classification Pipeline — Step by Step](#5-the-full-classification-pipeline--step-by-step)
6. [Key Classes and Their Responsibilities](#6-key-classes-and-their-responsibilities)
7. [Redis Caching in This Module](#7-redis-caching-in-this-module)
8. [How This Module Connects to Everything Else](#8-how-this-module-connects-to-everything-else)
9. [Package Structure and Architecture](#9-package-structure-and-architecture)
10. [Beginner Questions Answered](#10-beginner-questions-answered)

---

## 1. What Problem Does This Module Solve?

### Raw Commit Messages: The Problem at Scale

After Module 2 (Git History Ingestion) finishes its job, your PostgreSQL `commits` table might look something like this:

| id | commit_hash | author_name | commit_message | classification |
|----|------------|-------------|----------------|----------------|
| 1 | `a3f9bc1` | Alice | `feat: add user login page` | `UNKNOWN` |
| 2 | `b72d4e8` | Bob | `fixed the null pointer crash` | `UNKNOWN` |
| 3 | `c11ae23` | Alice | `wip` | `UNKNOWN` |
| 4 | `d09bc71` | Charlie | `update readme` | `UNKNOWN` |
| 5 | `e45fd12` | Bob | `refactor auth module` | `UNKNOWN` |
| ... | ... | ... | ... | `UNKNOWN` |

Notice the last column: every single commit starts as `UNKNOWN`. That's the default value set in the database migration (`classification VARCHAR(50) NOT NULL DEFAULT 'UNKNOWN'`).

Now imagine this table has **12,000 rows** — which is entirely normal for a production codebase. Can a human being read 12,000 commit messages and understand "what kind of work was done in this repo"? Absolutely not. And even if one person could, it's unscalable, subjective, and not queryable.

### The Real-World Analogy: Your Email Inbox

Think about your email inbox. You receive hundreds of emails per day. If every email sat there unlabeled, you'd have to read each one to know what it is. But modern email clients label them: **Work**, **Promotions**, **Spam**, **Personal**, **Receipts**.

Once labeled, you can:
- Filter by type: "Show me only Work emails"
- Count types: "How many Spam emails arrived this week?"
- Set rules: "If it's Spam, archive it automatically"
- Detect patterns: "I'm getting more Promotions than last month"

Commit classification does **exactly the same thing for your Git history**. It reads the raw commit message, determines what *kind* of work that commit represents, and stamps a label — `FEATURE`, `BUGFIX`, `REFACTOR`, etc. — onto every row in the `commits` table.

### What Would Be Missing Without Classification?

Without classification, the system could answer:
- "How many commits exist in this repository?" ✅

But it could **not** answer:
- "What percentage of commits are bug fixes vs. new features?" ❌
- "How many bug-fixing commits happened last month?" ❌
- "Show me all commits that added new features to the auth module" ❌
- "Is this team spending more time fixing bugs than building new things?" ❌
- "What features were added last month?" (Dev B's natural language query) ❌

Classification transforms raw, opaque text strings into **structured, queryable, meaningful data**. It is the first step of turning a Git repository from a data dump into a knowledge base.

---

## 2. The Seven Commit Types

These seven values are defined in [`CommitType.java`](../src/main/java/com/codearcheology/analysis/enums/CommitType.java):

```java
public enum CommitType {
    FEATURE,
    BUGFIX,
    REFACTOR,
    DOCS,
    CHORE,
    TEST,
    UNKNOWN
}
```

Let's go through each one:

---

### `FEATURE` — New Functionality

A commit that **adds something new** that didn't exist before. A new endpoint, a new page, a new configuration option, a new API method.

**Real examples of commit messages that map to FEATURE:**
```
feat: add user registration page
feat(auth): implement OAuth2 login with Google
add payment gateway integration
implement dark mode toggle
new: export to CSV functionality
```

**Mental model**: The product does something today that it could NOT do yesterday.

---

### `BUGFIX` — Fixing Something Broken

A commit that **corrects broken or incorrect behavior**. Something was wrong, and now it's right.

**Real examples:**
```
fix: resolve null pointer in UserService
fix(api): correct 404 response for missing users
fixed the login crash on iOS Safari
bug: pagination breaks on empty results
resolves #241: cart total shows wrong amount
```

**Mental model**: The product had a defect. This commit removes it.

---

### `REFACTOR` — Restructuring Without Behavior Change

A commit that **restructures, simplifies, or reorganizes existing code** — but does not change what the code does from the user's perspective. Think of it like rearranging your closet: the clothes haven't changed, just where they're stored.

**Real examples:**
```
refactor: extract auth logic into AuthService
cleanup: remove unused import statements
clean up payment module
optimize database query for commit lookup
refactor: split UserController into UserReadController and UserWriteController
```

**Mental model**: "The behavior is the same. The code is cleaner/faster/simpler."

---

### `DOCS` — Documentation Changes

Commits that **only change documentation files**, comments, READMEs, wikis, or inline code comments. No functional code changed.

**Real examples:**
```
docs: update README with setup instructions
add comments to explain the rate limiter
update API docs for /repositories endpoint
fix typo in CONTRIBUTING.md
```

**Mental model**: A developer reading the code tomorrow will understand it better. No runtime behavior changed.

---

### `TEST` — Adding or Updating Tests

Commits that **add new tests**, update existing ones, add test fixtures (mocks, stubs, helpers), or configure testing infrastructure.

**Real examples:**
```
test: add unit tests for CommitClassificationService
add integration test for repository ingestion pipeline
mock GitHub API in CI tests
assert correct commit count after batch insert
```

**Mental model**: These commits improve confidence in the code but do not add new features or fix bugs directly.

---

### `CHORE` — Maintenance Work

Commits that **don't touch the core application logic** but keep the project infrastructure running. This includes dependency upgrades, CI/CD pipeline changes, build script changes, linter configuration, etc.

**Real examples:**
```
chore: bump Spring Boot from 3.1 to 3.2
chore(ci): add GitHub Actions workflow
update pom.xml dependencies
chore: configure Checkstyle rules
```

**Mental model**: Your project is a restaurant. Features are new menu items. A chore is replacing the dishwasher — necessary, invisible to customers, but crucial.

> **Important note**: In the current implementation, `CHORE` is defined as an enum value and is detected by the Conventional Commit check (prefix `chore:`), but there is no keyword fallback for it. This means a commit written as "bump spring boot version" (without the `chore:` prefix) would fall through to `UNKNOWN`. This is an intentional trade-off: "chore" is ambiguous enough that guessing from keywords risks false positives.

---

### `UNKNOWN` — Cannot Be Determined

When **neither** the Conventional Commit pattern **nor** any keyword matches, the commit is labeled `UNKNOWN`.

**Real examples of messages that produce UNKNOWN:**
```
wip
asdfgh
final changes
stuff
more updates
temp commit
```

**Why is `UNKNOWN` a valid and important category — not an error?**

Think about it this way: if you have a pile of letters and can't read the address on one of them, the right answer is to set it aside in an "Unreadable" pile — **not** to guess and deliver it to the wrong house. `UNKNOWN` is honest. It tells you: "This commit message was not informative enough for classification."

In fact, having many `UNKNOWN` commits tells you something useful about the team: they are **not writing good commit messages**. That's a meaningful analytical signal in itself — the system can flag this as a code health issue.

---

## 3. The Conventional Commit Standard

### What Is Conventional Commits?

The [Conventional Commits specification](https://www.conventionalcommits.org/) is a **community-agreed standard** for writing commit messages in a machine-readable format. It was created to solve a simple but annoying problem: every developer writes commit messages differently, making automated tooling (like changelogs, release notes, and semantic versioning) very hard.

The format is:

```
<type>(<optional scope>): <short description>
```

**Examples:**
```
feat: add login page
fix: null pointer in UserService
refactor(auth): extract token validation logic
docs: update API reference
chore: upgrade Lombok to 1.18.30
test: add unit tests for ClassificationService
```

The part **before the colon** is the `type`. The part **in parentheses** (optional) is the `scope` — which module or area of code this change relates to. The part **after the colon** is the human description.

### Why Did the Industry Create This?

Before Conventional Commits, a commit history might look like:
```
final fix
works now
addressing PR comments
lol fixed it
TODO: cleanup later
```

This is unreadable by machines and barely readable by humans. With the standard in place:
```
fix: resolve race condition in session manager
feat(auth): add refresh token support
chore: update CI workflow for Node 20
```

Now tools can automatically:
- Generate changelogs (group all `feat:` commits under "New Features")
- Calculate the next semantic version (`fix` → patch bump, `feat` → minor bump)
- Filter commit history by type

Your system leverages this same structure to classify commits **without any AI or language model** — just pattern matching.

---

### How `CommitClassificationService.java` Detects It

Here is the exact regex pattern used:

```java
private static final Pattern CONVENTIONAL_COMMIT_PATTERN =
    Pattern.compile("^(feat|fix|refactor|docs|chore|test)(?:\\(.*?\\))?:.*", Pattern.CASE_INSENSITIVE);
```

Let's break this down piece by piece:

| Part | What It Means |
|------|--------------|
| `^` | Must start at the very beginning of the string |
| `(feat\|fix\|refactor\|docs\|chore\|test)` | One of these exact type words (captured as Group 1) |
| `(?:\\(.*?\\))?` | **Optional** scope: `(anything)` in parentheses — the `?` means it can be absent |
| `:` | Must have a colon right after the type/scope |
| `.*` | Any text after the colon (the description) |
| `Pattern.CASE_INSENSITIVE` | `FEAT:` and `feat:` are both valid |

**What "Group 1" means**: When the regex matches, `matcher.group(1)` extracts just the type word (e.g., `"feat"`, `"fix"`). That extracted word is then mapped to the corresponding `CommitType` enum value.

### Type Mapping Table

| Conventional Prefix | Maps To |
|--------------------|---------|
| `feat` | `CommitType.FEATURE` |
| `fix` | `CommitType.BUGFIX` |
| `refactor` | `CommitType.REFACTOR` |
| `docs` | `CommitType.DOCS` |
| `chore` | `CommitType.CHORE` |
| `test` | `CommitType.TEST` |
| anything else | `CommitType.UNKNOWN` (the `default` branch) |

### Examples

| Commit Message | Regex Match? | Group 1 | Result |
|---------------|-------------|---------|--------|
| `feat: add login page` | ✅ | `feat` | `FEATURE` |
| `fix(auth): null pointer crash` | ✅ | `fix` | `BUGFIX` |
| `REFACTOR: clean up auth module` | ✅ (case-insensitive) | `refactor` | `REFACTOR` |
| `chore(ci): upgrade GitHub Actions` | ✅ | `chore` | `CHORE` |
| `fixed the login bug` | ❌ (no colon structure) | — | Falls to keyword check |
| `add new dashboard` | ❌ | — | Falls to keyword check |

---

## 4. The Keyword Fallback Strategy

### What Happens When There's No Conventional Prefix?

The real world is messy. Many teams don't follow Conventional Commits. Their commit messages look like:

```
fixed the navbar crash
added test for payment flow
cleaned up auth service
```

These don't match the regex. So the system moves to **Step 2: Keyword Matching** — a set of `String.contains()` checks on the lowercase commit message.

### What Is Keyword Matching?

"Keyword matching" is exactly what it sounds like: you check if a known word appears anywhere in the commit message. It's not fancy — there's no AI, no machine learning, no probability scoring. Just:

```java
if (lowerCaseMsg.contains("fix")) → return CommitType.BUGFIX
```

This is called a **heuristic** (more on this word in Section 10).

### The Complete Keyword Map

Here is every keyword check in [`CommitClassificationService.java`](../src/main/java/com/codearcheology/analysis/enums/CommitType.java), in the exact order they are checked:

#### Group 1: Tests
```java
if (lowerCaseMsg.contains("test") || lowerCaseMsg.contains("mock") || lowerCaseMsg.contains("assert"))
    → CommitType.TEST
```
**Keywords**: `test`, `mock`, `assert`

**Why checked first?** Test-related commits are very specific. You rarely say "test" in a commit unless it really is about testing. Checking it early avoids misclassification (e.g., a message like "add unit test that fixes regression" would correctly be `TEST`, not `BUGFIX`).

#### Group 2: Documentation
```java
if (lowerCaseMsg.contains("doc") || lowerCaseMsg.contains("readme") || lowerCaseMsg.contains("comments"))
    → CommitType.DOCS
```
**Keywords**: `doc`, `readme`, `comments`

**Note**: `"doc"` matches both "doc" and "docs" and "documentation" (substring match).

#### Group 3: Refactoring
```java
if (lowerCaseMsg.contains("refactor") || lowerCaseMsg.contains("cleanup") ||
    lowerCaseMsg.contains("clean up") || lowerCaseMsg.contains("optimize"))
    → CommitType.REFACTOR
```
**Keywords**: `refactor`, `cleanup`, `clean up`, `optimize`

#### Group 4: Bug Fixes
```java
if (lowerCaseMsg.contains("fix") || lowerCaseMsg.contains("resolves") ||
    lowerCaseMsg.contains("closes") || lowerCaseMsg.contains("bug"))
    → CommitType.BUGFIX
```
**Keywords**: `fix`, `resolves`, `closes`, `bug`

**Why does `closes` indicate a BUGFIX?** In GitHub, developers often write "closes #123" in a commit message when they are closing a bug ticket. It's a strong signal.

#### Group 5: Features (Last Resort)
```java
if (lowerCaseMsg.contains("add") || lowerCaseMsg.contains("implement") ||
    lowerCaseMsg.contains("feature") || lowerCaseMsg.startsWith("new:"))
    → CommitType.FEATURE
```
**Keywords**: `add`, `implement`, `feature`, `new:`

**Why checked LAST?** The word "add" is extremely generic. "Add test for login" should be `TEST`, not `FEATURE`. By checking `TEST` and `DOCS` first, we give those more specific categories priority. If nothing specific matches, and the message says "add", we assume it's a feature.

### The Final Fallback

If none of the keyword groups match either:

```java
return CommitType.UNKNOWN;
```

That's it. No guess, no forced categorization. Honest `UNKNOWN`.

### Walk-Through Example

**Input message**: `"fixed the navbar crash in mobile view"`

1. Lowercase it → `"fixed the navbar crash in mobile view"`
2. Try Conventional Commit regex → ❌ No `feat:`, `fix:`, etc.
3. Keyword check 1 (TEST): contains `test`? No. Contains `mock`? No. Contains `assert`? No. → ❌
4. Keyword check 2 (DOCS): contains `doc`? No. Contains `readme`? No. Contains `comments`? No. → ❌
5. Keyword check 3 (REFACTOR): contains `refactor`? No. Contains `cleanup`? No. Contains `clean up`? No. Contains `optimize`? No. → ❌
6. Keyword check 4 (BUGFIX): contains `fix`? **YES** ("fixed" contains "fix") → ✅
7. Return `CommitType.BUGFIX` ✅

---

## 5. The Full Classification Pipeline — Step by Step

Now let's trace the complete journey of classification through the entire system.

### Where Does It Start? (The Trigger Point)

After Module 2's Git ingestion is done, [`CommitBatchService.java`](../src/main/java/com/codearcheology/repository/service/CommitBatchService.java) is responsible for saving commits into the database. **Classification happens here, at insert time** — not as a separate later step.

Look at this key section of `CommitBatchService.java`:

```java
// Phase 1: classify all — no DB connection held
Map<String, CommitType> classifications = revCommits.parallelStream()
    .collect(Collectors.toMap(
        RevCommit::getName,
        rc -> commitClassificationService.classifyCommit(rc.getFullMessage()),
        (existing, replacement) -> existing
    ));
```

This says: **for every commit being processed, call `classifyCommit()` right now, before even touching the database.** The result is stored in a `Map<String, CommitType>` where the key is the commit SHA hash and the value is the classification.

Then during database persistence:

```java
// 🔥 Enum-based Commit Classification
commit.setClassification(
    classifications.get(revCommit.getName())
);
```

The classification is attached to each `Commit` entity before it's saved. **So every commit row enters the database already classified.**

---

### Inside `classifyCommit()` — The Logic

Here is the complete method with annotations:

```java
@Cacheable(value = "commitClassifications", key = "#commitMessage")
public CommitType classifyCommit(String commitMessage) {

    log.info("CACHE MISS: Executing heavy classification logic for: '{}'", commitMessage);

    // Guard: null or blank message → UNKNOWN immediately
    if (commitMessage == null || commitMessage.trim().isEmpty()) {
        return CommitType.UNKNOWN;
    }

    String lowerCaseMsg = commitMessage.toLowerCase().trim();

    // ─── STEP 1: Try Conventional Commit format ──────────────────────────
    Matcher matcher = CONVENTIONAL_COMMIT_PATTERN.matcher(lowerCaseMsg);
    if (matcher.matches()) {
        String prefix = matcher.group(1);  // e.g., "feat", "fix"
        return switch (prefix) {
            case "feat"     -> CommitType.FEATURE;
            case "fix"      -> CommitType.BUGFIX;
            case "refactor" -> CommitType.REFACTOR;
            case "docs"     -> CommitType.DOCS;
            case "chore"    -> CommitType.CHORE;
            case "test"     -> CommitType.TEST;
            default         -> CommitType.UNKNOWN;
        };
    }

    // ─── STEP 2: Keyword fallback ────────────────────────────────────────
    // (checked in order: TEST → DOCS → REFACTOR → BUGFIX → FEATURE)
    if (lowerCaseMsg.contains("test") || lowerCaseMsg.contains("mock") || lowerCaseMsg.contains("assert"))
        return CommitType.TEST;

    if (lowerCaseMsg.contains("doc") || lowerCaseMsg.contains("readme") || lowerCaseMsg.contains("comments"))
        return CommitType.DOCS;

    if (lowerCaseMsg.contains("refactor") || lowerCaseMsg.contains("cleanup") ||
            lowerCaseMsg.contains("clean up") || lowerCaseMsg.contains("optimize"))
        return CommitType.REFACTOR;

    if (lowerCaseMsg.contains("fix") || lowerCaseMsg.contains("resolves") ||
            lowerCaseMsg.contains("closes") || lowerCaseMsg.contains("bug"))
        return CommitType.BUGFIX;

    if (lowerCaseMsg.contains("add") || lowerCaseMsg.contains("implement") ||
            lowerCaseMsg.contains("feature") || lowerCaseMsg.startsWith("new:"))
        return CommitType.FEATURE;

    // ─── STEP 3: Nothing matched ─────────────────────────────────────────
    return CommitType.UNKNOWN;
}
```

---

### The Complete Flow Diagram

```
Module 2 (GitIngestionService)
         │
         │ gives revCommit objects to...
         ▼
CommitBatchService.saveCommitsInBatches()
         │
         │ for each RevCommit in parallelStream:
         │    call commitClassificationService.classifyCommit(message)
         │
         ▼
CommitClassificationService.classifyCommit(message)
    │
    ├─ Is message null/empty?          → UNKNOWN
    ├─ Does it match Conventional      → Extract type prefix
    │  Commit regex?                      Map to CommitType enum
    │                                     Return immediately ✅
    ├─ Does it contain TEST keywords?  → TEST ✅
    ├─ Does it contain DOCS keywords?  → DOCS ✅
    ├─ Does it contain REFACTOR        → REFACTOR ✅
    │  keywords?
    ├─ Does it contain BUGFIX          → BUGFIX ✅
    │  keywords?
    ├─ Does it contain FEATURE         → FEATURE ✅
    │  keywords?
    └─ None matched                    → UNKNOWN ✅
         │
         │ Result: CommitType enum value
         ▼
CommitBatchService
         │
         │ commit.setClassification(result)
         ▼
PostgreSQL commits table
    classification column = "FEATURE" / "BUGFIX" / etc.
```

### Is It Done Per-Commit or in Bulk?

Classification is done **for all commits before any DB writes happen** — as a bulk `parallelStream()` operation. This is a deliberate performance optimization:

1. **Phase 1 (Classification)**: All `classifyCommit()` calls run in parallel. No database connection needed. Pure CPU/memory work.
2. **Phase 2 (Persistence)**: A single transaction writes all the classified commits to the database in batches of 500.

This design keeps the database transaction as short as possible, which reduces lock contention and prevents timeouts for large repositories.

### Where Is the Result Stored?

In the `commits` table, in the column named **`classification`**.

- **Database type**: `VARCHAR(50)` with a default of `'UNKNOWN'`
- **Java type**: `CommitType` enum, stored as its string name (e.g., `"FEATURE"`, `"BUGFIX"`)
- **JPA annotation on the entity**: `@Enumerated(EnumType.STRING)` — tells Hibernate to store the enum's name, not its ordinal number

```java
// From Commit.java
@Enumerated(EnumType.STRING)
@Column(name = "classification", nullable = false)
private CommitType classification;
```

There are also **two PostgreSQL indexes** on this column for fast querying:

```sql
CREATE INDEX idx_commits_classification ON commits(classification);
CREATE INDEX idx_commits_repo_classification ON commits(repository_id, classification);
```

This means queries like "give me all BUGFIX commits for repository #5" are extremely fast.

---

## 6. Key Classes and Their Responsibilities

### `CommitClassificationService.java` — The Brain

**Single Responsibility**: Given a raw commit message string, return a `CommitType`. That's it.

This class knows **nothing** about databases, repositories, or JGit. It is a pure function wrapped in a Spring `@Service`. Give it text, it gives you a label.

It lives under `com.codearcheology.analysis.service` — the `analysis` package — because classification is a form of analysis: it derives new, structured meaning from raw input data.

---

### `CommitType` Enum — Why an Enum, Not a String?

An **enum** in Java is a special type that defines a fixed, closed set of named constants. Think of it like a traffic light: it can only be `RED`, `YELLOW`, or `GREEN`. You can't invent a new color.

Using `CommitType` enum instead of plain strings (`"BUGFIX"`, `"FEATURE"`) gives you these benefits:

| Plain String | Enum |
|---|---|
| `"BUGFIX"` — can also be `"bugfix"`, `"Bug Fix"`, `"BUG_FIX"` | Only `CommitType.BUGFIX` exists. Typos cause compile errors. |
| No IDE autocomplete | Full IDE autocomplete — impossible to mistype |
| Can store any garbage value | Only the 7 defined values are allowed |
| Comparisons require `.equals()` carefully | Can use `==` for comparison |
| Not self-documenting | Code is self-documenting — reading it is clear |

The enum is defined in `com.codearcheology.analysis.enums.CommitType`:

```java
public enum CommitType {
    FEATURE,
    BUGFIX,
    REFACTOR,
    DOCS,
    CHORE,
    TEST,
    UNKNOWN
}
```

Because of `@Enumerated(EnumType.STRING)` on the JPA entity, the database stores `"FEATURE"` (the name), not `0`, `1`, `2` (the ordinal position). This means the database is still human-readable even without the Java code.

---

### `EnrichmentStatus` Enum — A Different Kind of State Tracking

`EnrichmentStatus` is **not** about commit classification. It tracks the **GitHub Enrichment pipeline** (Module 4 — fetching PRs and Issues). Don't confuse the two.

```java
public enum EnrichmentStatus {
    PENDING,        // Enrichment never started
    FETCHING_PRS,   // Currently downloading Pull Requests from GitHub API
    FETCHING_ISSUES,// Currently downloading Issues from GitHub API
    LINKING,        // Matching commits to PRs and Issues
    COMPLETED,      // All done successfully
    PARTIAL,        // Done but some data is missing (API timeouts, etc.)
    FAILED          // Something went catastrophically wrong
}
```

This is a **state machine** — it can only move forward through these states. The comment in the source file even draws the diagram:

```
PENDING → FETCHING_PRS → FETCHING_ISSUES → LINKING → COMPLETED
                                                    → PARTIAL
(any stage) → FAILED
```

This is stored on the `repositories` table (not `commits`). The classification module is not involved with this — I mention it here because the file lives in the same `analysis/enums` package, and beginners often confuse the two.

---

### The `commits` Table — What It Looks Like After Classification

After the module runs, a row in the `commits` table looks like:

```sql
SELECT id, commit_hash, author_name, commit_message, classification
FROM commits
WHERE repository_id = 1
LIMIT 5;
```

| id | commit_hash | author_name | commit_message | classification |
|----|------------|-------------|----------------|----------------|
| 1 | `a3f9bc1` | Alice | `feat: add user login page` | `FEATURE` |
| 2 | `b72d4e8` | Bob | `fixed the null pointer crash` | `BUGFIX` |
| 3 | `c11ae23` | Alice | `wip` | `UNKNOWN` |
| 4 | `d09bc71` | Charlie | `update readme` | `DOCS` |
| 5 | `e45fd12` | Bob | `refactor auth module` | `REFACTOR` |

Every row is now labeled. The data has gone from opaque to queryable.

---

## 7. Redis Caching in This Module

### What Is Redis?

**Redis** (Remote Dictionary Server) is an in-memory data store — imagine a giant, incredibly fast `HashMap` that lives on its own server. Reading from Redis is measured in **microseconds** (millionths of a second). Reading from PostgreSQL is measured in **milliseconds** (thousandths of a second) or more.

It is used as a **cache** — a place to remember results you've already computed, so you don't recompute them.

### Why Is Caching Needed Here?

Consider what happens during a repository ingestion:

- A popular open-source project might have 50,000 commits.
- Many of those commits will have identical or near-identical messages. Think about how many repositories have commits that say `"Merge branch 'main' into feature/x"`, or `"fix: typo"`, or `"chore: update dependencies"`.
- Even within one repository, `"fix: typo"` might appear 200 times across history.

Without caching, you'd call `classifyCommit("fix: typo")` **200 times**, running the same regex and string checks each time. With caching, you run it **once**, cache the result, and return the cached result 199 more times.

For 50,000 commits, this can mean the difference between 50,000 regex evaluations and 5,000 (if only 10% of messages are unique).

---

### The `@Cacheable` Annotation — How It Works

```java
@Cacheable(value = "commitClassifications", key = "#commitMessage")
public CommitType classifyCommit(String commitMessage) {
    log.info("CACHE MISS: Executing heavy classification logic for: '{}'", commitMessage);
    // ... all the classification logic
}
```

The `@Cacheable` annotation is **Spring's caching abstraction**. Here's what it does:

1. When `classifyCommit("feat: add login")` is called the **first time**:
   - Spring checks Redis: "Is there a cached result for key `feat: add login`?"
   - Cache **miss** → The actual method body runs. Result is `CommitType.FEATURE`.
   - Spring stores `"feat: add login"` → `FEATURE` in Redis.
   - The log line `"CACHE MISS: Executing heavy classification logic..."` prints.

2. When `classifyCommit("feat: add login")` is called the **second time** (with the same message):
   - Spring checks Redis: "Is there a cached result for key `feat: add login`?"
   - Cache **hit** → The **method body never runs**. Spring returns `FEATURE` directly from Redis.
   - The log line does **NOT** print.
   - Zero regex processing. Near-instant response.

The key insight: **the method body is skipped entirely on a cache hit**. The `@Cacheable` annotation wraps the method, intercepts the call, and short-circuits execution.

---

### What Exactly Is Stored in Redis?

| Redis Key | Redis Value |
|-----------|-------------|
| `"feat: add user login"` | `"FEATURE"` (serialized as JSON by Jackson) |
| `"fix: null pointer crash"` | `"BUGFIX"` |
| `"wip"` | `"UNKNOWN"` |

The key is the **exact commit message string**. The value is the **CommitType** (stored as its JSON representation, since `GenericJackson2JsonRedisSerializer` is configured in `RedisConfig.java`).

---

### Time-to-Live (TTL) — How Long Does Cache Last?

From `application.yml`:

```yaml
spring:
  cache:
    redis:
      time-to-live: 3600000  # 1 hour in milliseconds
```

The TTL is **1 hour (3,600,000 milliseconds)**. After 1 hour, a cached entry expires and is deleted from Redis automatically.

**Why 1 hour?**

- Classification results are **deterministic** — the same commit message will always produce the same result. They don't change.
- But we don't want Redis to grow unboundedly with millions of entries forever.
- 1 hour is long enough to cover any single repository ingestion (which rarely takes more than an hour), ensuring cache hits throughout the entire ingestion run.
- After the TTL expires, the memory is freed. The next request for that message simply classifies again.

**Why is caching safe here?**

Classification is a **pure function** — given the same input, it always returns the same output. This is the golden rule for caching safety. If "feat: add login" maps to `FEATURE` now, it will still map to `FEATURE` an hour from now. There's no state that could change the answer.

---

### How `RedisConfig.java` Wires This Up

```java
@Configuration
public class RedisConfig {

    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        // Keys are stored as plain readable strings
        template.setKeySerializer(new StringRedisSerializer());
        template.setHashKeySerializer(new StringRedisSerializer());

        // Values are stored as JSON (using Jackson serializer)
        template.setValueSerializer(new GenericJackson2JsonRedisSerializer());
        template.setHashValueSerializer(new GenericJackson2JsonRedisSerializer());

        template.afterPropertiesSet();
        return template;
    }
}
```

**What this does**:
- Creates a `RedisTemplate` bean — the main Redis client object Spring uses
- `StringRedisSerializer` for keys → keys are human-readable strings (the commit message)
- `GenericJackson2JsonRedisSerializer` for values → values are JSON (so `CommitType.FEATURE` is stored as `"FEATURE"`)

The `@EnableCaching` annotation (present elsewhere in the main application class) tells Spring to activate the `@Cacheable` interceptor system. And the `spring.cache.type: redis` in `application.yml` tells Spring: "When you cache, use Redis — not in-memory."

---

## 8. How This Module Connects to Everything Else

Classification is the **pivot point** of the entire system. It's where raw data becomes intelligence.

### Depends On (Upstream)

**Module 1 — Repository Management**:
- The `Repository` entity (with its `id`) must exist in the database before any commits can be inserted. Commits have a foreign key to the `repositories` table.
- Classification cannot begin until a repository record exists and its Git clone is on disk.

**Module 2 — Git History Ingestion**:
- Classification cannot happen before ingestion because it needs `RevCommit` objects — which only exist after JGit has walked the commit history.
- The `CommitBatchService` orchestrates both: it receives commits from `GitIngestionService`, classifies them via `CommitClassificationService`, and saves them together.
- **Order is strictly enforced**: ingest → classify → save. All in one pipeline.

---

### Feeds Into (Downstream)

#### GitHub Enrichment (Module 4 — `EnrichmentService.java`)
- Enrichment fetches Pull Requests and Issues from the GitHub API and **links** them to commits.
- Knowing a commit is `BUGFIX` helps when **filtering which PRs to prioritize**. When linking a `BUGFIX` commit to a closed issue, the system can surface that link more prominently.
- The analytical pipeline "which bug fixes were linked to issues?" only works because classification and enrichment are both complete.

#### Context Builder / AI Layer (`ContextBuilderService.java`)
- The Context Builder assembles relevant commits to answer developer questions. When a developer asks "explain the authentication changes in the last 6 months," the context builder can **filter by classification** to exclude mundane `CHORE` commits and focus on `FEATURE` and `REFACTOR` commits.
- Classification labels serve as pre-computed filters, making retrieval faster and more relevant.

#### Analytics Endpoints (`CommitRepository.java`)
There are actual JPQL queries built on top of the `classification` column:

```java
// From CommitRepository.java
@Query("""
    SELECT new com.codearcheology.repository.dto.CommitTypeSummaryDTO(
        c.classification,
        COUNT(c.id)
    )
    FROM Commit c
    WHERE c.repository.id = :repositoryId
    GROUP BY c.classification
    ORDER BY COUNT(c.id) DESC
""")
List<CommitTypeSummaryDTO> getCommitTypeSummary(@Param("repositoryId") Long repositoryId);
```

This query powers a **dashboard** that shows something like:

| Classification | Count |
|---|---|
| FEATURE | 1,240 |
| BUGFIX | 892 |
| REFACTOR | 340 |
| DOCS | 201 |
| UNKNOWN | 185 |
| TEST | 112 |
| CHORE | 89 |

This is directly fed from the `classification` column. Without classification, this would just be a count of all commits — meaningless.

#### Natural Language Query Engine (Dev B — Future Module)
Dev B is building the natural language interface. When a user types:
- *"What features were added last month?"* → The engine queries `WHERE classification = 'FEATURE' AND commit_date >= ...`
- *"How many bugs were fixed this sprint?"* → `WHERE classification = 'BUGFIX' AND commit_date BETWEEN ...`
- *"Show me refactoring work on the auth module"* → `WHERE classification = 'REFACTOR' AND ...`

The `classification` column is the **vocabulary** that makes natural language queries translate to precise SQL. Without it, every query would require full-text search through thousands of raw commit messages.

---

## 9. Package Structure and Architecture

### Why `analysis/` and Not `repository/`?

There are two major top-level packages in this system:

```
com.codearcheology/
├── repository/     ← Raw data management
│   ├── entity/     (Commit, Repository, FileEntity...)
│   ├── service/    (GitIngestionService, CommitBatchService...)
│   └── controller/ (CommitController, RepositoryController...)
│
├── analysis/       ← Derived intelligence
│   ├── enums/      (CommitType, EnrichmentStatus)
│   └── service/    (CommitClassificationService, EnrichmentService...)
│
├── context/        ← AI/context building
├── config/         ← Infrastructure (Redis, Async, OpenAPI...)
└── shared/         ← Utilities and DTOs used everywhere
```

**The conceptual difference**:

| `repository/` | `analysis/` |
|---|---|
| Deals with **what exists** in the repo | Deals with **what it means** |
| Raw facts: commit hashes, messages, diffs, file paths | Derived intelligence: types, enrichment, linked issues |
| Input to the system | Output of the system's thinking |
| Reading from Git | Reading from Git data + adding new meaning |

`CommitClassificationService` is an **analysis** service because it doesn't retrieve or store raw data — it **derives new meaning** (the `CommitType`) from existing raw data (the `commit_message`).

### Other Services in the `analysis/` Package

| Service | Purpose |
|---|---|
| `CommitClassificationService` | Assigns `CommitType` labels to commit messages |
| `EnrichmentService` | Fetches PRs and Issues from GitHub API; links them to commits |
| `CommitLinkingService` | Links commits to PRs via commit SHA matching |
| `GitHubApiClient` | HTTP client for the GitHub REST API |

All of these are grouped together because they all **enrich raw repository data with additional meaning** — they are the analytical brain of the system, not the data plumbing.

---

## 10. Beginner Questions Answered

### Q: Why not use an AI/LLM to classify every commit?

Great question. The short answer: **cost, speed, and correctness at scale**.

- A repository can have 50,000+ commits. Calling an LLM (like GPT-4) for each one would cost money per API call and take minutes to hours even with parallelism.
- LLMs can give inconsistent results — "feat: add login" might be `FEATURE` one day and `FUNCTIONALITY_ADDITION` another if you're not careful with prompting.
- For **structured classification with known categories**, a regex + keyword approach is faster, cheaper, perfectly consistent, and just as accurate for well-written commit messages.
- LLMs are better suited for open-ended understanding (e.g., "summarize what this commit does"), which is a different problem solved by the AI/context layer.

That said — if the team adds an LLM later, it could be used specifically for `UNKNOWN` commits to try to rescue a classification. The system is designed to make that easy.

---

### Q: What is a "heuristic" and why are heuristics used here?

A **heuristic** is a rule of thumb — a "good enough" shortcut that works most of the time, even though it's not mathematically perfect.

"If the message contains the word 'fix', it's probably a bug fix" is a heuristic. It's not guaranteed — someone could write "fix the menu alignment" as a FEATURE — but it's right often enough to be useful at scale.

Heuristics are used here because:
1. The problem doesn't require perfection — even 80-90% accuracy is extremely valuable
2. They are infinitely faster than alternatives (no model inference, no network call)
3. They are completely transparent — you can read the code and know exactly why a classification was made
4. For well-adopted standards (Conventional Commits), accuracy approaches 100%

---

### Q: Why does the order matter — Conventional Commit check FIRST, then keywords?

Because **Conventional Commits are unambiguous**. A message that starts with `feat:` is declared by the developer to be a feature. It's explicit, not guessed.

Keywords are guesses. `"add"` usually means a feature, but not always. If you ran keywords first, a message like `"feat: add login page"` might match `"add"` and return `FEATURE` — which happens to be right, but for the wrong reason. Worse, `"test: add mock for AuthService"` contains `"add"`, and if keywords ran first, you'd miss the `test:` prefix and return `FEATURE` instead of `TEST`.

By checking the deterministic, unambiguous pattern first, you get the most reliable answer when available. Keywords only kick in when the developer didn't follow the standard.

---

### Q: Can a commit belong to more than one type?

No. The system assigns **exactly one type** per commit. This is by design.

Real world: A commit might fix a bug AND add a test for it. Developers sometimes say "fix: resolve crash, also add test". In the current system, the Conventional Commit prefix `fix:` wins → `BUGFIX`. The test aspect is "lost" from the classification perspective.

This is a deliberate trade-off: simplicity and performance win. Multi-label classification would require a different algorithm, more complex queries, and more complex UI. The current approach covers the vast majority of cases well.

If this becomes a pain point, the `CommitType` could evolve into a collection stored in a separate table — but that's a future enhancement.

---

### Q: What happens to UNKNOWN commits — are they useless or still valuable?

**Very much still valuable**, for several reasons:

1. **They are still in the database** with all their metadata (author, date, files changed, diff). The classification simply doesn't add a type label.
2. **They signal poor commit hygiene**. A repository with 30% `UNKNOWN` commits is telling you: "the team doesn't write descriptive commit messages." This is itself an analytical insight the system can surface.
3. **They still appear in full-text searches**. The Context Builder's FTS (Full-Text Search) system searches `commit_message` directly — `UNKNOWN` commits are still findable.
4. **They can be re-classified in the future**. If better heuristics or an LLM classifier is added, `UNKNOWN` commits can be reclassified without re-running ingestion.

---

### Q: If a developer writes "asdfgh" or "wip", what category does it get?

Let's trace `"wip"` through the pipeline:

1. Not null/empty → continue
2. Lowercase: `"wip"`
3. Conventional Commit regex: `"wip"` → ❌ (no `feat:`, `fix:`, etc.)
4. Contains `"test"`, `"mock"`, `"assert"`? → ❌
5. Contains `"doc"`, `"readme"`, `"comments"`? → ❌
6. Contains `"refactor"`, `"cleanup"`, `"clean up"`, `"optimize"`? → ❌
7. Contains `"fix"`, `"resolves"`, `"closes"`, `"bug"`? → ❌
8. Contains `"add"`, `"implement"`, `"feature"`? → ❌
9. `startsWith("new:")`? → ❌
10. Return `CommitType.UNKNOWN` ✅

For `"asdfgh"` — same result: `UNKNOWN`.

This is the correct behavior. The system doesn't guess. It honestly says "I don't know" rather than forcing an arbitrary label.

---

## Summary: Why This Module Matters

The Commit Classification module is deceptively small — just 82 lines in `CommitClassificationService.java`. But it is architecturally critical:

1. It runs **at ingestion time**, so every commit enters the database already labeled.
2. It enables **all downstream analytics** — dashboards, health metrics, natural language queries, AI context building.
3. It uses a **two-tier strategy**: fast, deterministic regex for standards-compliant messages, and keyword heuristics as a graceful fallback.
4. It uses **Redis caching** to eliminate redundant processing across thousands of identical-message commits.
5. It transforms raw text into a **queryable, structured vocabulary** that the entire analytical layer speaks.

Without it, the system would know *what* happened (raw commits). With it, the system knows *why* it happened — and that's the difference between a data dump and an intelligence tool.

---

*Explanation written against the actual source code of the Code Archaeology System. All code references are accurate as of the time of writing.*
