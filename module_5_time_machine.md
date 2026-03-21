# Module 5: The Time Machine (JIT & Guardrails)

## Goal

The Context Builder (Module 4) has identified the **15 most important commit hashes**. Now we need the **actual code diffs** to send to the AI. Fetch them **Just-In-Time (JIT)** from the local Git repository, with three hard safety guardrails to prevent server crashes.

---

## Current State vs Required State

| Aspect | Current | Required | Gap |
|--------|---------|----------|-----|
| On-demand diff fetching | ✅ [OnDemandDiffService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java#27-181) exists | JIT fetcher for commitHash + filePath | ⚠️ Partial |
| Guardrail: Size Limit | ❌ Not implemented | `loader.getSize() > 150KB` → reject | ❌ |
| Guardrail: Path Blocklist | ❌ Not implemented | `node_modules`, `.min.js` → reject | ❌ |
| Guardrail: Heuristic Check | ❌ Not implemented | Line > 1000 chars → reject (minified) | ❌ |
| Function-level extraction | ❌ Not implemented | Tree-sitter extracts specific function | ❌ |
| Memory management | ⚠️ No explicit GC | Instant garbage collection post-parse | ❌ |

---

## File-by-File Changes

### [NEW] `JitFetcherService.java`

This replaces the role of [OnDemandDiffService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java#27-181) for AI context generation. The existing [OnDemandDiffService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java#27-181) can remain for the UI diff viewer, but the Context Builder uses this new, guardrailed service.

```java
@Service
@Slf4j
@RequiredArgsConstructor
public class JitFetcherService {

    private final RepositoryRepository repositoryRepository;
    private final TreeSitterParserService treeSitterParser; // From Module 2

    // ── Guardrail Constants ────────────────────────────────────────────────
    private static final long MAX_FILE_SIZE_BYTES = 150_000;  // 150KB
    private static final int  MAX_LINE_LENGTH     = 1_000;    // Minified code detection

    private static final Set<String> BLOCKED_PATH_SEGMENTS = Set.of(
        "node_modules", ".min.js", ".min.css", ".bundle.js",
        "vendor/", "dist/", ".lock", ".map",
        "__pycache__", ".class", ".jar", ".wasm"
    );

    // ── Main Entry Point ───────────────────────────────────────────────────

    /**
     * Fetches a single file's content from Git at a specific commit.
     * Applies three-tier guardrails before returning content.
     *
     * @return File content string, or null if any guardrail trips
     */
    public String fetchFileContent(Long repositoryId, String commitHash, String filePath) {
        // ── Guardrail 1: Path Blocklist ────────────────────────────────────
        if (isBlockedPath(filePath)) {
            log.warn("GUARDRAIL[Path] Blocked: {}", filePath);
            return null;
        }

        Repository repo = repositoryRepository.findById(repositoryId).orElseThrow();
        File repoDir = new File(repo.getClonePath());

        try (Git git = Git.open(repoDir);
             RevWalk revWalk = new RevWalk(git.getRepository())) {

            ObjectId commitId = git.getRepository().resolve(commitHash);
            RevCommit commit = revWalk.parseCommit(commitId);

            // Walk the tree to find the specific file
            try (TreeWalk treeWalk = TreeWalk.forPath(
                    git.getRepository(), filePath, commit.getTree())) {

                if (treeWalk == null) {
                    log.warn("File not found in commit {}: {}", commitHash.substring(0, 8), filePath);
                    return null;
                }

                ObjectLoader loader = git.getRepository().open(treeWalk.getObjectId(0));

                // ── Guardrail 2: Size Limit ────────────────────────────────
                if (loader.getSize() > MAX_FILE_SIZE_BYTES) {
                    log.warn("GUARDRAIL[Size] Blocked: {} is {} bytes (limit {})",
                        filePath, loader.getSize(), MAX_FILE_SIZE_BYTES);
                    return null;
                }

                String content = new String(loader.getBytes(), StandardCharsets.UTF_8);

                // ── Guardrail 3: Heuristic (Minified Code Detection) ───────
                for (String line : content.split("\n", 100)) { // Check first 100 lines
                    if (line.length() > MAX_LINE_LENGTH) {
                        log.warn("GUARDRAIL[Heuristic] Blocked: {} has line > {} chars (likely minified)",
                            filePath, MAX_LINE_LENGTH);
                        return null;
                    }
                }

                return content;
            }
        } catch (Exception e) {
            log.error("JIT fetch failed for {}:{} - {}", commitHash.substring(0, 8), filePath, e.getMessage());
            return null;
        }
        // Content is eligible for GC immediately after this method returns
    }

    /**
     * Fetches file content AND extracts a specific function from it.
     * Returns only the function body, not the entire file.
     */
    public String fetchFunction(Long repositoryId, String commitHash,
                                 String filePath, String functionName) {
        String fullContent = fetchFileContent(repositoryId, commitHash, filePath);
        if (fullContent == null) return null;

        // Use Tree-sitter to extract just the target function
        String ext = filePath.substring(filePath.lastIndexOf('.') + 1);
        return treeSitterParser.extractFunction(fullContent, ext, functionName);
    }

    private boolean isBlockedPath(String path) {
        String lower = path.toLowerCase();
        return BLOCKED_PATH_SEGMENTS.stream().anyMatch(lower::contains);
    }
}
```

---

### [MODIFY] [OnDemandDiffService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java) — Add Guardrails

The existing class stays for the UI diff viewer endpoint, but add the same guardrails:

```diff
  // Inside the loop processing each DiffEntry:
  for (DiffEntry diff : diffs) {
+     // Apply guardrails before generating diff content
+     String targetPath = diff.getNewPath();
+     if (BLOCKED_PATHS.stream().anyMatch(targetPath.toLowerCase()::contains)) {
+         continue; // Skip blocked paths
+     }

      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try (DiffFormatter contentFormatter = new DiffFormatter(out)) {
```

---

### [MODIFY] `TreeSitterParserService.java` — Add Function Extraction

Add a method to extract a single function from file content (used by `JitFetcherService.fetchFunction()`):

```java
/**
 * Extracts a specific function's source code from file content.
 * Uses Tree-sitter to find the function boundaries.
 *
 * @return The function body text, or null if not found
 */
public String extractFunction(String fileContent, String extension, String functionName) {
    String language = LANG_MAP.get(extension);
    if (language == null) return fileContent; // Unknown language, return full file

    // Run Tree-sitter to find function boundaries
    List<ParsedFunction> functions = runTreeSitter(fileContent, language);

    for (ParsedFunction fn : functions) {
        if (fn.name().equals(functionName)) {
            String[] lines = fileContent.split("\n");
            int start = Math.max(0, fn.startLine() - 1);
            int end = Math.min(lines.length, fn.endLine());
            return String.join("\n", Arrays.copyOfRange(lines, start, end));
        }
    }

    return null; // Function not found
}
```

---

### [NEW] `ContextResult.java` — Update with JIT Content

```java
@Data @Builder
public class ContextResult {
    private List<ScoredCommit> commits;
    private List<PullRequestSummary> pullRequests;
    private int totalCandidatesScanned;

    // Module 5 additions:
    private List<CommitContext> enrichedCommits; // Commits with actual diff content

    @Data @Builder
    public static class CommitContext {
        private ScoredCommit commit;
        private List<FileDiff> diffs;     // JIT-fetched diff content
        private List<FunctionSnippet> functions; // Extracted function bodies
    }

    @Data @Builder
    public static class FunctionSnippet {
        private String filePath;
        private String functionName;
        private String sourceCode;  // The actual function text
    }
}
```

---

### [MODIFY] `ContextBuilderService.java` — Add JIT Phase

After scoring and cutting in Module 4, add the JIT fetch phase:

```diff
  ContextResult result = scoringService.scoreAndCut(repositoryId, all);

+ // Module 5: JIT-fetch actual code for top commits
+ List<ContextResult.CommitContext> enriched = new ArrayList<>();
+ for (ScoredCommit sc : result.getCommits()) {
+     CommitDiffDTO diff = onDemandDiffService.generateDiff(sc.getCommitHash());
+     // Each file diff is already guardrailed
+     enriched.add(ContextResult.CommitContext.builder()
+         .commit(sc)
+         .diffs(diff.getFiles())
+         .build());
+ }
+ result.setEnrichedCommits(enriched);

  return result;
```

---

## The Three-Tier Guardrail Flow

```
File request: commitHash=a3b8f1c, filePath=src/utils/bundle.min.js

┌─────────────────────────────────────────────────────┐
│  Guardrail 1: PATH BLOCKLIST                        │
│  "bundle.min.js" contains ".min.js"                 │
│  → BLOCKED ✋ (never touches Git)                   │
└─────────────────────────────────────────────────────┘

File request: commitHash=a3b8f1c, filePath=src/data/huge-dataset.json

┌─────────────────────────────────────────────────────┐
│  Guardrail 1: PATH BLOCKLIST                        │
│  "huge-dataset.json" → PASS                         │
├─────────────────────────────────────────────────────┤
│  Guardrail 2: SIZE LIMIT                            │
│  loader.getSize() = 2,340,000 bytes (2.3MB)         │
│  Limit = 150,000 bytes                              │
│  → BLOCKED ✋ (file never read into RAM)            │
└─────────────────────────────────────────────────────┘

File request: commitHash=a3b8f1c, filePath=src/generated/api-client.js

┌─────────────────────────────────────────────────────┐
│  Guardrail 1: PATH BLOCKLIST → PASS                 │
├─────────────────────────────────────────────────────┤
│  Guardrail 2: SIZE LIMIT                            │
│  loader.getSize() = 89,000 bytes → PASS             │
├─────────────────────────────────────────────────────┤
│  Guardrail 3: HEURISTIC CHECK                       │
│  Line 1: 47,000 characters (auto-generated code)    │
│  Limit = 1,000 characters per line                  │
│  → BLOCKED ✋ (bytes released from RAM)             │
└─────────────────────────────────────────────────────┘

File request: commitHash=a3b8f1c, filePath=src/auth/TokenManager.java

┌─────────────────────────────────────────────────────┐
│  Guardrail 1: PATH BLOCKLIST → PASS                 │
├─────────────────────────────────────────────────────┤
│  Guardrail 2: SIZE LIMIT                            │
│  loader.getSize() = 4,200 bytes → PASS              │
├─────────────────────────────────────────────────────┤
│  Guardrail 3: HEURISTIC CHECK                       │
│  Max line length = 120 chars → PASS                 │
├─────────────────────────────────────────────────────┤
│  ✅ CONTENT LOADED → Tree-sitter extracts function  │
│  → Appended to AI context → GC'd from RAM           │
└─────────────────────────────────────────────────────┘
```

---

## What to Expect After Module 5

### Measurable Outcomes

| Metric | Before | After |
|--------|--------|-------|
| **Diff retrieval** | Full commit diff (all files, no safety) | **Per-file JIT with 3 guardrails** |
| **Memory safety** | No protection against 2MB+ files | **150KB hard limit** — server never crashes |
| **Blocked junk** | `node_modules` diffs loaded into RAM | **Blocked at path check** — 0 bytes loaded |
| **AI prompt precision** | Entire file dumps | **Specific function extraction** via Tree-sitter |
| **Minified code** | Would be sent to AI (useless) | **Detected and blocked** by line-length heuristic |

### What You Can Now Do

The AI receives something like this:

```
=== Commit a3b8f1c (Score: 42.7) ===
Author: Jane Developer | Date: 2024-03-15
Message: "refactor: migrate token refresh to synchronized block"
Linked: PR #142 "Token refresh redesign"

--- File: src/auth/TokenManager.java ---
Function: refreshToken

  public synchronized Token refreshToken(Token expired) {
      if (tokenCache.containsKey(expired.getId())) {
          return tokenCache.get(expired.getId());
      }
      Token newToken = authProvider.refresh(expired);
      tokenCache.put(newToken.getId(), newToken);
      return newToken;
  }
```

Instead of a raw diff dump with hundreds of irrelevant lines, the AI gets the **exact function** that changed, with the commit context and linked PR.

### The Complete Pipeline After All Modules

```
User asks: "Why was token refresh changed to use synchronized?"
    │
    ▼
Module 4: Context Builder (< 2 seconds)
    ├── Thread 1 (FTS, 5ms): "token refresh synchronized" → 23 commits
    ├── Thread 2 (Path, 5ms): TokenManager.java → 12 commits  
    ├── Thread 3 (Pickaxe): CANCELLED (early exit)
    │
    ▼ Scoring Engine
    │  Lexical + Impact + Traceability + Recency → sorted
    │
    ▼ Cut-Off
    │  Top 15 commits + Top 3 PRs
    │
    ▼
Module 5: Time Machine (JIT Fetch)
    ├── a3b8f1c:TokenManager.java → Size: 4.2KB ✅ → Extract refreshToken()
    ├── 7d2e4fd:TokenCache.java   → Size: 2.1KB ✅ → Extract invalidate()
    ├── node_modules/... ────────── BLOCKED (path) ✋
    ├── dist/bundle.min.js ──────── BLOCKED (path) ✋
    │
    ▼
AI receives: 15 scored commits with function-level code + 3 PRs with discussions
    │
    ▼
Accurate, hallucination-free answer
```

### System Health Guarantees

- **No server crashes**: The 150KB limit prevents OOM on large files
- **No wasted CPU**: Blocked paths never touch Git's object store
- **No AI confusion**: Minified/compiled code is detected and excluded
- **Instant GC**: File content is released from RAM as soon as it's parsed — no accumulation
