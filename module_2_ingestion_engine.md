# Module 2: The Ingestion Engine (HEAD-First Processing)

## Goal

When a user adds a repository, it should be **ready in under 30 seconds**. Achieve this by splitting ingestion into a fast **Lightweight Sweep** for history (metadata + churn numbers) and a **Deep Parse** exclusively for the present (Tree-sitter AST of HEAD).

---

## Current State vs Required State

| Aspect | Current | Required | Gap |
|--------|---------|----------|-----|
| Step 1: Bare clone | ✅ [cloneRepositoryBare()](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java#69-106) | JGit bare clone | Aligned |
| Step 2: Lines added/deleted | ⚠️ Set to `0` (stub) | Compute inline via EditList | ❌ Critical Bug |
| tsvector population during sweep | ❌ Not done | DB triggers auto-handle this | ✅ (after Module 1) |
| Step 3: HEAD-first AST parse | ❌ Not implemented | Tree-sitter → `function_entities` table | ❌ Major Gap |
| `function_entities` table | ❌ Doesn't exist | New table for parsed functions | ❌ |
| Ingestion speed | Variable (background diff job adds minutes) | Under 30 seconds | ❌ |

---

## File-by-File Changes

### Step 2: Fix the Lightweight Sweep

#### [MODIFY] [GitIngestionService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java)

**The critical bug** — lines 261-263 set all churn data to zero:

```diff
- // 🔥 CRITICAL: Lines are set to 0 to avoid "Missing Blob" errors
- change.setLinesAdded(0);
- change.setLinesDeleted(0);
- change.setDiffContent(null);

+ // Compute actual line counts from EditList
+ try {
+     EditList edits = df.toFileHeader(diff).toEditList();
+     int added = 0, deleted = 0;
+     for (Edit edit : edits) {
+         added += edit.getLengthB();
+         deleted += edit.getLengthA();
+     }
+     change.setLinesAdded(added);
+     change.setLinesDeleted(deleted);
+ } catch (Exception e) {
+     change.setLinesAdded(0);
+     change.setLinesDeleted(0);
+ }
```

**Also** add aggregate line counts to the [Commit](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Commit.java#10-65) entity after processing all its diffs:

```java
// After the diffs loop for each commit
int totalAdded = 0, totalDeleted = 0;
for (CommitFileChange c : /* this commit's changes */) {
    totalAdded += c.getLinesAdded();
    totalDeleted += c.getLinesDeleted();
}
commitEntity.setLinesAdded(totalAdded);
commitEntity.setLinesDeleted(totalDeleted);
```

**Required imports to add:**
```java
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
```

---

#### [NEW] `V9__add_commit_line_counts.sql`

```sql
ALTER TABLE commits ADD COLUMN IF NOT EXISTS lines_added INTEGER DEFAULT 0;
ALTER TABLE commits ADD COLUMN IF NOT EXISTS lines_deleted INTEGER DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_commits_churn
    ON commits(repository_id, lines_added, lines_deleted);
```

---

#### [MODIFY] [Commit.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Commit.java)

```diff
+ @Column(name = "lines_added")
+ private Integer linesAdded = 0;
+
+ @Column(name = "lines_deleted")
+ private Integer linesDeleted = 0;
```

---

### Step 3: HEAD-First AST Parse

#### [NEW] `V8__create_function_entities.sql`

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

#### [NEW] `FunctionEntity.java`

```java
@Entity
@Table(name = "function_entities")
@Getter @Setter
public class FunctionEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "repository_id", nullable = false)
    private Repository repository;

    @Column(name = "file_path", nullable = false, length = 1000)
    private String filePath;

    @Column(name = "function_name", nullable = false, length = 500)
    private String functionName;

    @Column(name = "language", length = 50)
    private String language;  // "java", "python", "javascript"

    @Column(name = "start_line") private Integer startLine;
    @Column(name = "end_line")   private Integer endLine;

    @Column(name = "signature", columnDefinition = "TEXT")
    private String signature;  // "public void processRepository(String, Long)"

    @Column(name = "commit_hash", length = 40)
    private String commitHash;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
```

---

#### [NEW] `FunctionEntityRepository.java`

```java
public interface FunctionEntityRepository extends JpaRepository<FunctionEntity, Long> {
    List<FunctionEntity> findByRepositoryId(Long repositoryId);
    List<FunctionEntity> findByRepositoryIdAndFilePath(Long repositoryId, String filePath);
    @Modifying @Query("DELETE FROM FunctionEntity f WHERE f.repository.id = :repoId")
    void deleteByRepositoryId(@Param("repoId") Long repoId);
}
```

---

#### [NEW] `TreeSitterParserService.java`

```java
@Service
@Slf4j
@RequiredArgsConstructor
public class TreeSitterParserService {

    private final FunctionEntityRepository functionEntityRepository;

    private static final Map<String, String> LANG_MAP = Map.of(
        "java", "java", "py", "python", "js", "javascript",
        "ts", "typescript", "go", "go", "rs", "rust"
    );

    private static final Set<String> SKIP_DIRS = Set.of(
        "node_modules", ".git", "vendor", "dist", "build", "target", ".idea"
    );

    public void parseHeadCommit(Git git, Long repositoryId, Repository repoRef) {
        // 1. Clear old function entities (re-parse on refresh)
        functionEntityRepository.deleteByRepositoryId(repositoryId);

        // 2. Resolve HEAD tree
        ObjectId head = git.getRepository().resolve("HEAD");
        RevCommit headCommit = new RevWalk(git.getRepository()).parseCommit(head);

        // 3. TreeWalk over HEAD tree
        try (TreeWalk treeWalk = new TreeWalk(git.getRepository())) {
            treeWalk.addTree(headCommit.getTree());
            treeWalk.setRecursive(true);

            List<FunctionEntity> batch = new ArrayList<>();
            while (treeWalk.next()) {
                String path = treeWalk.getPathString();
                if (shouldSkip(path)) continue;

                String ext = getExtension(path);
                String lang = LANG_MAP.get(ext);
                if (lang == null) continue;

                // 4. Load file content from Git object store
                ObjectLoader loader = git.getRepository()
                    .open(treeWalk.getObjectId(0));
                String content = new String(loader.getBytes(), StandardCharsets.UTF_8);

                // 5. Parse via Tree-sitter (subprocess or JNI)
                List<ParsedFunction> functions = runTreeSitter(content, lang);

                for (ParsedFunction fn : functions) {
                    FunctionEntity entity = new FunctionEntity();
                    entity.setRepository(repoRef);
                    entity.setFilePath(path);
                    entity.setFunctionName(fn.name());
                    entity.setLanguage(lang);
                    entity.setStartLine(fn.startLine());
                    entity.setEndLine(fn.endLine());
                    entity.setSignature(fn.signature());
                    entity.setCommitHash(headCommit.getName());
                    entity.setCreatedAt(LocalDateTime.now());
                    batch.add(entity);
                }

                if (batch.size() >= 500) {
                    functionEntityRepository.saveAll(batch);
                    batch.clear();
                }
            }
            if (!batch.isEmpty()) functionEntityRepository.saveAll(batch);
        }
    }
}
```

> **Tree-sitter integration options:**
> - **Subprocess** (recommended for v1): Install `tree-sitter` CLI, invoke via `ProcessBuilder`, parse JSON AST output
> - **JNI bindings**: Faster but requires native library management per OS
> - **GraalVM polyglot**: Run Node.js tree-sitter bindings via GraalVM

---

#### [MODIFY] [RepositoryService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java)

Add the AST parse call after ingestion:

```diff
  gitIngestionService.processRepository(repoUrl, repo.getId());

+ // Module 2 Step 3: HEAD-First AST Parse
+ try (Git git = Git.open(Path.of(storageConfig.getPath(), "repo-" + repo.getId()).toFile())) {
+     treeSitterParserService.parseHeadCommit(git, repo.getId(), repo);
+     log.info("HEAD-first AST parse completed for {}", repoName);
+ } catch (Exception e) {
+     log.warn("AST parse failed (non-fatal): {}", e.getMessage());
+ }

- // 🔥 NEW: Trigger the background diff math instantly!
- diffBackfillJob.triggerBackgroundProcessing();
```

---

#### [MODIFY] [pom.xml](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/pom.xml)

Add Tree-sitter dependency (if using JNI):
```xml
<!-- Tree-sitter Java bindings (or use subprocess approach) -->
<!-- <dependency>
    <groupId>io.github.AstroTechies</groupId>
    <artifactId>tree-sitter-java</artifactId>
    <version>0.22.6</version>
</dependency> -->
```

---

## What to Expect After Module 2

### Measurable Outcomes

| Metric | Before | After |
|--------|--------|-------|
| **Ingestion time** | Minutes (full walk + background diff job) | **< 30 seconds** for most repos |
| **Hotspot accuracy** | ❌ All `linesAdded=0` — useless | ✅ Accurate churn data for every file change |
| **Code understanding** | File paths only | **Function-level map** — every method, its signature, its location |
| **Background jobs** | [DiffBackfillJob](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/DiffBackfillJob.java#27-136) runs for minutes post-ingestion | **None** — everything computed inline |

### What You Can Now Do

**1. Accurate Hotspot Detection:**
```sql
-- Files with most churn (now returns real data, not zeros)
SELECT f.file_path, SUM(cfc.lines_added + cfc.lines_deleted) AS churn
FROM commit_file_changes cfc JOIN files f ON cfc.file_id = f.id
WHERE f.repository_id = 1
GROUP BY f.file_path ORDER BY churn DESC LIMIT 20;
```

**2. Architecture Map:**
```sql
-- "Show me all functions in the auth module"
SELECT function_name, signature, file_path, start_line, end_line
FROM function_entities
WHERE repository_id = 1 AND file_path LIKE '%/auth/%';
```

Returns something like:
| function_name | signature | file_path | start_line |
|--------------|-----------|-----------|------------|
| `validateToken` | `public boolean validateToken(String)` | `src/auth/TokenValidator.java` | 42 |
| `refreshToken` | `public Token refreshToken(Token)` | `src/auth/TokenService.java` | 88 |
| `authenticate` | `public User authenticate(Credentials)` | `src/auth/AuthService.java` | 15 |

### System State After Module 2

```
User adds repo
  └─→ Step 1: Bare clone (JGit, ~5-15s)
  └─→ Step 2: Lightweight Sweep (walk history, compute churn, tsvector auto-populates)
  └─→ Step 3: HEAD-First Parse (Tree-sitter extracts functions from current files)
  └─→ READY (total < 30 seconds)

PostgreSQL now contains:
  • Accurate linesAdded/linesDeleted per file change
  • Aggregate churn per commit
  • Full function map of the current architecture
  • Searchable tsvector tokens (from Module 1)
```
