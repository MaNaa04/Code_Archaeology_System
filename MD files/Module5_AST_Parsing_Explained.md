# Module 5 — AST Parsing (TreeSitter)
### Complete Beginner-Friendly Explanation

> **Files covered in this module**
> | File | Package | Role |
> |------|---------|------|
> | [UniversalAstParser.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/UniversalAstParser.java) | `analysis.ast` | The core parser — speaks every language |
> | [ParsedFunction.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/ParsedFunction.java) | `analysis.ast` | Data capsule for one extracted function |
> | [TreeSitterParserService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/TreeSitterParserService.java) | `repository.service` | Orchestrator — drives the full HEAD parse |
> | [JitFetcherService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JitFetcherService.java) | `context.service` | Real-time function code extraction at query time |
> | [FunctionEntity.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/FunctionEntity.java) | `repository.entity` | JPA entity — maps to `function_entities` table |
> | [V7__create_function_tracking_tables.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V7__create_function_tracking_tables.sql) | `db/migration` | Creates `function_entities` and `commit_function_changes` |
> | [V10__enhance_function_entities.sql](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/resources/db/migration/V10__enhance_function_entities.sql) | `db/migration` | Adds `file_path`, `start_line`, `end_line`, `commit_hash` |
> | [RepositoryService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java) | `repository.service` | Triggers AST parse after Git ingestion |

---

## 1. What Problem Does This Module Solve?

### File-level vs. Function-level Understanding

After Modules 1–4, the system knows:

- ✅ **Which repository** was cloned
- ✅ **Which commits** exist and what their messages say
- ✅ **Which files** changed in each commit (e.g., `PaymentService.java changed in commit abc123`)
- ✅ **How many lines** were added/deleted in those files
- ✅ **Why** they changed (linked PR/Issue from GitHub)

But here's what it still does **NOT** know:

> *PaymentService.java has 30 methods. Which specific method was touched in commit abc123?*

That gap is what Module 5 fills.

### The Book Analogy

Imagine you're editing a 400-page book. Someone tells you:

> "Chapter 12 was modified."

That's **file-level knowledge**. Useful, but vague. Now imagine being told:

> "Paragraph 3 on page 247 — the one describing the refund policy — was rewritten."

That's **function-level knowledge**. Now you know *exactly* what changed and why it might matter.

For an AI system trying to answer "what bugs were fixed in the payment system?", knowing that `processRefund()` was touched in a BUGFIX commit is vastly more useful than knowing `PaymentService.java` was touched. The AI can say:

> "The `processRefund()` method in `PaymentService.java` was modified in commit abc123, which was classified as a BUGFIX and linked to GitHub Issue #88 titled 'Refunds failing for partial payments.'"

**Without function-level data**, the AI can only say:

> "PaymentService.java was modified in several commits."

That's nearly useless for precise debugging or code archaeology.

---

## 2. What Is an AST and Why Does It Exist?

### Breaking Down "Abstract Syntax Tree"

- **Abstract** — It doesn't store *how* the code is formatted (spaces, tabs, newlines). It only stores the *meaning*.
- **Syntax** — It understands the grammar rules of the programming language.
- **Tree** — The information is organized as a tree structure, where each node contains one concept.

### Why Not Just Search Code as Plain Text?

Imagine you want to find all function definitions in a Java file using plain text search. You might try to find lines that match `public ... void ... (`. But consider:

```java
// This is a comment about public void doSomething()
@Override
public
void doSomething(String arg) {
```

A text search would either miss this (it's split across lines) or match the comment. Regular expressions get complicated fast and still break on edge cases.

An AST, on the other hand, *understands* the language. It knows the difference between a comment and a declaration.

### Mental Model: The AST for a Simple Function

```java
public int add(int a, int b) {
    return a + b;
}
```

Conceptually, the AST looks like this (simplified):

```
method_declaration
├── modifiers → "public"
├── type → "int"
├── name (identifier) → "add"
├── parameters
│   ├── formal_parameter → int a
│   └── formal_parameter → int b
└── body (block)
    └── return_statement
        └── binary_expression
            ├── left → "a"
            ├── operator → "+"
            └── right → "b"
```

Every word has been understood in context. The AST knows:
- `add` is the **function name** (it's an `identifier` node child of `method_declaration`)
- `int a` and `int b` are **parameters**
- `return a + b` is a **return statement** containing a **binary expression**

### What ASTs Enable That Text Search Cannot

| Question | Plain Text Search | AST |
|---|---|---|
| What is this function's name? | Fragile regex | Read `identifier` child node |
| Where does this function start/end? | Count braces (error-prone) | `getStartPoint()` / `getEndPoint()` |
| What are the parameters? | Very complex regex | Walk `parameters` node |
| Is this in a comment? | Very hard | AST simply never includes comments in declarations |
| Does this language use `:` or `{` to start a body? | Requires separate logic per language | Grammar files encode this per language |

This is why compilers, linters (ESLint, Checkstyle), formatters (Prettier), and IDE refactoring tools all use ASTs internally.

---

## 3. What Is TreeSitter and Why Is It Used Here?

### Who Made It and Why

TreeSitter was created by Max Brunsfeld at GitHub (now maintained as an open-source project). The problem it was built to solve: **how do you build a fast, robust code parser that works for every programming language, in real time, even in editors where files are half-written and syntactically broken?**

Traditional parsers (like the one inside the Java compiler `javac`) are designed for *correct* code only. They fail on partially-written code. TreeSitter was designed to handle even broken/incomplete code gracefully — it always produces *some* tree, even if the file has syntax errors.

### What Makes TreeSitter Different

Most language-specific tools can only parse one language:
- **JavaParser** → only Java
- **Babel** → only JavaScript/TypeScript  
- **Pygments** → Python

If you used these tools, you'd need a different dependency for every language, a different API, different output formats, and different maintenance burden.

**TreeSitter** provides:
- A **single, uniform API** for all languages
- `TSParser`, `TSTree`, `TSNode` — the same classes whether you're parsing Java, Go, or Python
- **Grammar files** that define each language separately

### Grammar Files

A TreeSitter grammar is a file (written in JavaScript) that describes the rules of a programming language — what keywords exist, what valid expressions look like, how statements nest. For example, the Java grammar file says things like:

> "A `method_declaration` must have: access modifiers, a return type, an `identifier` (the name), parameters in parentheses, and a `block` body."

TreeSitter compiles these grammar files into native C code (a `.dll` on Windows, `.so` on Linux). When your Java code calls `new TreeSitterJava()`, it loads this compiled native grammar.

### Why Not Language-Specific Tools?

The system needs to parse Java, Python, JavaScript, Go, C/C++, C#, Ruby, and PHP — all in one Spring Boot service. Using 8 separate parsing libraries would mean:
- 8 different dependency chains
- 8 different APIs to write code against
- 8 different failure modes to handle

TreeSitter gives one API. `UniversalAstParser.java` handles all languages through a single code path.

### Native Bindings

"Native bindings" means that the Java code is calling compiled C/C++ code directly, using the JVM's **Java Native Interface (JNI)**. The TreeSitter grammar DLLs are native libraries — not Java code. This is why crashes are possible (explained in Section 8).

---

## 4. What Languages Does This Module Support?

From the actual constructor code in [`UniversalAstParser.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/UniversalAstParser.java#L43-L87):

| Extension | Language | "Function" node types extracted |
|-----------|----------|---------------------------------|
| `.java` | Java | `method_declaration` |
| `.py` | Python | `function_definition` |
| `.js` | JavaScript | `function_declaration`, `method_definition` |
| `.ts`, `.tsx` | TypeScript / TSX | `function_declaration`, `method_definition` |
| `.go` | Go | `function_declaration`, `method_declaration` |
| `.c`, `.cpp`, `.h` | C / C++ / Headers | `function_definition` |
| `.cs` | C# | `method_declaration` |
| `.rb` | Ruby | `method` |
| `.php` | PHP | `method_declaration` |
| ~~`.rs`~~ | ~~Rust~~ | **DISABLED** — TreeSitter Rust grammar crashes JVM on Windows |

> [!CAUTION]
> **Rust is explicitly disabled.** The comments in the code document exactly why:
> ```java
> // ⚠️ DISABLED — TreeSitterRust grammar crashes JVM on Windows with
> // EXCEPTION_ACCESS_VIOLATION at x86_64-windows-tree-sitter.dll+0x61d2.
> // Crash is instant on any .rs file (before timeout fires) at the same native
> // offset every time — confirms a grammar DLL bug, not file content.
> ```

### Why Does "Function" Mean Different Things Per Language?

Languages have different syntactic structures:
- **Java/C#** wrap everything in classes. The unit is a `method_declaration` *inside* a class.
- **Python** uses `def` — standalone or inside a class. TreeSitter calls it `function_definition`.
- **Go** has both standalone `func myFunc()` (`function_declaration`) and methods with receivers `func (r Receiver) myFunc()` (`method_declaration`).
- **Ruby** uses `def`/`end` blocks with no braces, so the signature delimiter is a newline (`"\n"`) not `{`.

`UniversalAstParser` handles this variation through the `LanguageConfig` inner class, which stores the correct node type names and signature delimiter *per language*. The parsing algorithm itself stays the same.

---

## 5. The Full AST Parsing Pipeline — Step by Step

### When Is It Triggered?

Parsing is triggered in [`RepositoryService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java#L116-L127) via an `onCommitsIngested` callback:

```java
Runnable onCommitsIngested = () -> {
    // Module 2 Step 3: HEAD-First AST Parse
    pipelineTasks.add(CompletableFuture.runAsync(() -> {
        try (Git git = Git.open(Path.of(clonePath).toFile())) {
            treeSitterParserService.parseHeadCommit(git.getRepository(), repo.getId());
        }
    }, taskExecutor));

    // Also triggers Enrichment in parallel at the same time
    pipelineTasks.add(CompletableFuture.runAsync(() -> {
        enrichmentService.ingestRepositoryMetadata(...);
    }, taskExecutor));
};

gitIngestionService.processRepository(repoUrl, repo.getId(), onCommitsIngested);
```

**The sequence is:**
1. `GitIngestionService` walks all commits and saves files/changes to DB
2. Once ALL file rows are committed, `onCommitsIngested.run()` fires
3. AST parsing and GitHub Enrichment launch **in parallel** via `CompletableFuture`
4. The main thread waits for both to finish with `.allOf(...).join()`

> [!IMPORTANT]
> The callback fires **only after files are saved to the database**. This is critical — `parseHeadCommit()` needs the `files` table populated so it can link each function to its `FileEntity`.

---

### Step-by-Step Inside `parseHeadCommit()`

([TreeSitterParserService.java, lines 53–169](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/TreeSitterParserService.java#L53-L169))

**Step 1 — Delete old functions**
```java
deleteExistingFunctions(repositoryId);
```
Before parsing, all previously stored functions for this repository are deleted. This ensures re-parsing produces a clean, up-to-date snapshot.

**Step 2 — Resolve HEAD**
```java
ObjectId head = gitRepo.resolve("HEAD");
RevCommit headCommit = revWalk.parseCommit(head);
String headHash = headCommit.getName();
```
JGit resolves the symbolic reference `HEAD` to an actual commit SHA. This is the *current state* of the repository.

**Step 3 — Build a file cache (zero extra DB queries)**
```java
Map<String, FileEntity> fileCache = fileRepository.findByRepositoryId(repositoryId)
    .stream()
    .collect(Collectors.toMap(FileEntity::getFilePath, f -> f, (a, b) -> a));
```
All `FileEntity` rows for this repo are loaded once into a `HashMap<filePath, FileEntity>`. Later, when a function is found in `src/PaymentService.java`, it can instantly look up the corresponding `FileEntity` object without hitting the database again.

**Step 4 — Walk every file in the HEAD tree**
```java
TreeWalk treeWalk = new TreeWalk(gitRepo);
treeWalk.addTree(headCommit.getTree());
treeWalk.setRecursive(true);

while (treeWalk.next()) {
    String path = treeWalk.getPathString();
```
JGit's `TreeWalk` walks the entire file tree of the HEAD commit, giving us the path of every file that *currently exists* in the repository.

**Step 5 — Filter files**

Three filters are applied:
```java
if (shouldSkip(path)) continue;           // Skip node_modules, .git, vendor, build...
if (!universalAstParser.supportsExtension(ext)) continue;  // Skip .md, .json, .yaml...
if (loader.getSize() > MAX_FILE_SIZE) continue;             // Skip files > 150KB
```

**Step 6 — Read file content and parse**
```java
String content = new String(loader.getBytes(), StandardCharsets.UTF_8);
log.debug("[AST] parsing: {} ({} bytes, ext={})", path, loader.getSize(), ext);
List<ParsedFunction> functions = universalAstParser.parse(content, ext);
```
The file's raw bytes are read from the Git object store and decoded as UTF-8. The path is logged *before* the native parse call — so if a JVM crash happens, the last log line reveals exactly which file caused it.

**Step 7 — Build `FunctionEntity` objects and batch**
```java
for (ParsedFunction fn : functions) {
    batch.add(FunctionEntity.builder()
        .repository(repoRef)
        .file(fileEntity)
        .filePath(path)
        .name(fn.getName())
        .signature(fn.getSignature())
        .language(ext.toUpperCase())
        .startLine(fn.getStartLine())
        .endLine(fn.getEndLine())
        .commitHash(headHash)
        .build());
}

if (batch.size() >= BATCH_SIZE) {   // BATCH_SIZE = 500
    saveBatchNative(batch);
    batch.clear();
}
```
Functions are accumulated in a list. Every 500 functions, they're flushed to the database via a raw JDBC batch insert for maximum performance.

---

### Inside `UniversalAstParser.parse()`

([UniversalAstParser.java, lines 93–141](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/UniversalAstParser.java#L93-L141))

```java
TSParser parser = new TSParser();
parser.setLanguage(config.getLanguage());        // e.g., TreeSitterJava
parser.setTimeoutMicros(500_000L);               // 500ms crash guard

TSTree tree = parser.parseString(null, content); // Feed source code → get back a tree

if (tree == null) { return functions; }          // Null-tree guard
TSNode rootNode = tree.getRootNode();
if (rootNode == null || rootNode.isNull()) { return functions; }

walkTreeAndExtractFunctions(rootNode, content, config, functions);
```

The `walkTreeAndExtractFunctions` method then recursively visits every node in the tree:

```java
private void walkTreeAndExtractFunctions(TSNode node, ...) {
    String type = node.getType();
    
    // Fast path: skip block bodies (no functions defined inside for-loops etc.)
    if (type.equals("block") || type.equals("suite") || ...) return;
    
    // Found a function!
    if (config.getFunctionNodeTypes().contains(type)) {
        String name = extractFunctionName(node, source);  // Find the "identifier" child
        String bodyText = getContent(source, node);       // Raw text of the whole function
        String signature = extractSignature(bodyText, config.getSignatureDelimiter()); // Up to "{"
        
        functions.add(ParsedFunction.builder()
            .name(name)
            .signature(signature)
            .startLine(node.getStartPoint().getRow() + 1)   // TreeSitter is 0-indexed
            .endLine(node.getEndPoint().getRow() + 1)
            .bodyText(bodyText)
            .build());
        
        return;   // Don't recurse into the function body looking for more functions
    }
    
    // Not a function node — recurse into its children
    for (int i = 0; i < node.getChildCount(); i++) {
        walkTreeAndExtractFunctions(node.getChild(i), ...);
    }
}
```

---

## 6. Key Classes and Their Responsibilities

### [`UniversalAstParser.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/UniversalAstParser.java)

**Single responsibility:** Take source code as a string + a file extension, return a list of `ParsedFunction` objects.

It is a Spring `@Component` — a singleton bean that gets injected wherever parsing is needed. Its constructor pre-builds a registry of 10 language configurations. It has exactly one public method: `parse(String content, String fileExtension)`.

The inner class `LanguageConfig` holds three things per language:
- The `TSLanguage` object (the native grammar DLL wrapper)
- A list of AST node type names that count as "functions"
- The signature delimiter character (how you know where the signature ends and the body begins)

### [`TreeSitterParserService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/TreeSitterParserService.java)

**Single responsibility:** Orchestrate the full HEAD parse — walk every file in a Git repo, call `UniversalAstParser` for each, and save results to the database.

It also exposes a second method `extractFunction(fileContent, extension, functionName)` used by `JitFetcherService` at query time — parse a file and return the source code of a named function.

Key implementation details:
- Uses `BATCH_SIZE = 500` to group inserts
- Uses `saveBatchNative()` with raw JDBC (not JPA `save()`) for maximum insert throughput
- Uses `ON CONFLICT ... DO NOTHING` to be idempotent — re-running the parse won't create duplicates

### [`ParsedFunction.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/ParsedFunction.java)

A plain data container (Lombok `@Data @Builder`). It's the "handoff object" between the parser and the database layer.

| Field | Type | Meaning |
|-------|------|---------|
| `name` | `String` | The function's identifier name — e.g., `processRefund` |
| `signature` | `String` | Everything before the opening brace — e.g., `public void processRefund(String txId)` |
| `startLine` | `int` | 1-indexed line where the function starts |
| `endLine` | `int` | 1-indexed line where the function ends |
| `bodyText` | `String` | The full raw source text of the entire function — used for JIT extraction and (future) complexity analysis |
| `cyclomaticComplexity` | `Integer` | **Currently null** — reserved for future static analysis |

Note: `ParsedFunction` is a temporary in-memory object. It is *not* persisted. It gets converted into a `FunctionEntity` by `TreeSitterParserService` before being saved to the DB.

---

## 7. What Tables Does This Module Populate?

### `function_entities` Table (V7 + V10)

Every row represents **one function/method discovered in the HEAD commit** of a repository.

| Column | Type | What It Means |
|--------|------|---------------|
| `id` | `BIGSERIAL` | Auto-generated primary key |
| `repository_id` | `BIGINT` | Which repository this function belongs to |
| `file_id` | `BIGINT` (nullable) | Foreign key to the `files` table — which file contains this function |
| `file_path` | `VARCHAR(1000)` | The path string, e.g., `src/main/java/PaymentService.java` |
| `name` | `VARCHAR(512)` | The function name — `processRefund` |
| `signature` | `TEXT` | The full signature — `public void processRefund(String txId)` |
| `language` | `VARCHAR(50)` | Uppercase extension — `JAVA`, `PYTHON`, `GO` |
| `start_line` | `INTEGER` | Line where the function begins |
| `end_line` | `INTEGER` | Line where the function ends |
| `commit_hash` | `VARCHAR(40)` | The SHA of the HEAD commit at the time of parsing |
| `created_at` | `TIMESTAMP` | When this row was inserted |

**Unique constraint:** `UNIQUE (repository_id, file_path, signature)` — you can't have two functions with the same signature in the same file.

### `commit_function_changes` Table (V7)

Every row represents **one function being touched by one commit**.

| Column | Type | What It Means |
|--------|------|---------------|
| `id` | `BIGSERIAL` | Auto-generated primary key |
| `commit_id` | `BIGINT` | Which commit modified this function |
| `function_id` | `BIGINT` | Which function was modified |
| `change_type` | `VARCHAR(50)` | One of: `ADDED`, `MODIFIED`, `DELETED`, `RENAMED` |
| `start_line` | `INT` | Line at which the function was located *in that commit* |
| `end_line` | `INT` | End line |
| `cyclomatic_complexity` | `INT` | (Reserved for future use) |
| `created_at` | `TIMESTAMP` | When this row was inserted |

> [!NOTE]
> The schema is created in V7 but the `commit_function_changes` table is currently **populated by future work** (Developer B's function-diff logic). The current module (Module 5) populates `function_entities`. The infrastructure is in place.

**Why track DELETED functions?** If `processRefund()` existed in commit A but not in commit B, that's a deletion — and it's just as important as an addition. A function disappearing often means a refactor, a merge, or a bug fix. Tracking it answers "when was this function alive?"

---

## 8. Native Crash Protection — What Is It and Why Is It Needed?

### What Is a "Native" Library?

Java runs inside the JVM — a sandbox. If Java code throws an exception, the JVM catches it, prints a stack trace, and keeps running. But TreeSitter grammars are written in C and compiled into native DLLs (`.dll` files on Windows). When Java calls into them via JNI (Java Native Interface), it steps *outside* the JVM sandbox.

If the C code has a bug — such as reading memory at an invalid address — the **entire JVM process crashes**. No `try/catch` can save you. No stack trace. Spring Boot is dead.

### What Risks Exist With TreeSitter?

1. **A malformed file** (e.g., a binary file accidentally given a `.java` extension) could confuse the parser's C code
2. **An extremely large or deeply nested file** could exhaust the parser's internal recursion stack
3. **A buggy grammar DLL** (like the Rust one on Windows) can crash on *any* file

### Protection Mechanism 1: Timeout (500ms)

```java
parser.setTimeoutMicros(500_000L); // 500ms
TSTree tree = parser.parseString(null, content);
```

TreeSitter has a built-in timeout feature. If parsing hasn't finished within 500ms, TreeSitter **gracefully returns `null`** instead of crashing. This protects against:
- Pathological files with astronomically deep nesting
- Files that are nearly valid but cause the parser to backtrack endlessly

500ms is generous — a legitimate source file of 150KB should parse in under 50ms.

### Protection Mechanism 2: Null-Tree Guard

```java
TSTree tree = parser.parseString(null, content);

if (tree == null) {
    log.warn("tree-sitter returned null TSTree for {} file — skipping", fileExtension);
    return functions;
}

TSNode rootNode = tree.getRootNode();

if (rootNode == null || rootNode.isNull()) {
    log.warn("tree-sitter returned null root node for {} file — skipping", fileExtension);
    return functions;
}
```

Even if TreeSitter returns a non-null `TSTree` object, its internal root node can be null in certain edge cases. Calling `getRootNode()` on a null tree — or calling `.getType()` on a null node — invokes C code with a null pointer, which is an instant JVM crash.

The guards return an empty list rather than proceeding.

### Without These Protections

Without the timeout: one badly formatted file in a repo would kill the entire Spring Boot process.  
Without the null guards: same result — one unusual file = server crash.

---

## 9. JIT Function Snippet Extraction

### What Is `JitFetcherService`?

[`JitFetcherService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JitFetcherService.java) lives in the `context` package — it's part of the AI Context Builder system. It uses TreeSitter *again*, but at **query time** (when an AI question is being answered), not at ingestion time.

### The Two Uses of TreeSitter: Ingestion vs. Query Time

| Moment | Who Uses It | Purpose | Result |
|--------|-------------|---------|--------|
| **Ingestion** (`parseHeadCommit`) | `TreeSitterParserService` | Index the whole repo | Saves function *metadata* (name, signature, lines) to `function_entities` table |
| **Query time** (`fetchFunction`) | `JitFetcherService` | Answer one AI question | Returns the actual **source code** of a specific function |

### How JIT Works

When the Context Builder is building an AI prompt and it needs the actual source code of `processRefund()`:

```java
// JitFetcherService.fetchFunction()
String fullContent = fetchFileContent(repositoryId, commitHash, filePath);
// → Reads the file from the bare Git clone on disk (using JGit)

return treeSitterParser.extractFunction(fullContent, ext, functionName);
// → Parses the file with TreeSitter, finds the named function, returns its lines
```

`TreeSitterParserService.extractFunction()` runs `UniversalAstParser.parse()` on the fly, finds the function by name, and returns `lines[startLine-1 .. endLine]` as a string.

### Why Not Store Full Source Code in the Database at Ingestion Time?

Storing the body text of every function for every file across potentially thousands of commits would be **enormous**. Consider a large open-source repo with 1,000 files × 20 functions each = 20,000 functions. If each function averages 50 lines of code × 80 characters = 4,000 bytes. That's 80MB just for the current HEAD state — and that would grow with every refresh.

Instead:
- **At ingestion:** Store *lightweight metadata* (name, signature, line numbers) — just a few hundred bytes per function
- **At query time:** Fetch *actual code* on demand from the Git object store (which is already on disk) — zero extra storage cost

The Git object store *is* the source of truth. There's no need to duplicate it in PostgreSQL.

---

## 10. HEAD-First Parsing Strategy — Explained in Depth

### What Is HEAD in Git?

In Git, `HEAD` is a pointer to the tip of the currently active branch — the most recent commit. Think of a book being actively written: `HEAD` is always pointing at the last page that was added.

When you do `git log` and see the first commit at the top, that's `HEAD`. Every other commit is in the past.

### What Does "Parse HEAD" Mean?

`TreeSitterParserService.parseHeadCommit()` only parses the **single snapshot** of the repository as it exists right now. It walks the tree of files in the HEAD commit and extracts functions from that snapshot.

```java
ObjectId head = gitRepo.resolve("HEAD");
RevCommit headCommit = revWalk.parseCommit(head);
// Walk headCommit.getTree() — the entire directory tree at HEAD
```

It does **not** go back through every historical commit and parse every historical version of every file.

### Why HEAD-First?

Parsing every version of every file across history would be massively expensive. A repository with 5,000 commits and 500 files would require potentially 2.5 million file parses. That would take hours or days.

The HEAD-First strategy is a **deliberate tradeoff**: parse only what matters most — the current state of the code. This gives:

- **Fast completion** — minutes, not days
- **Current accuracy** — the functions you see are the ones that exist *today*
- **Foundation for query-time JIT** — any historical commit's function can still be fetched on-demand by JitFetcherService

### What Does `function_entities` Represent?

The `function_entities` table represents **currently existing functions** — the functions visible in the HEAD commit at the time of the last parse. It is **not** a historical record of all functions that ever existed.

When you refresh the repository, `deleteExistingFunctions()` is called first, and then a fresh parse is done on the new HEAD. The table is always a current snapshot.

### Tradeoffs

| Gained | Lost |
|--------|------|
| ✅ Fast (minutes) | ❌ No history of deleted functions |
| ✅ Low storage | ❌ Don't know *when* a function first appeared |
| ✅ Always current | ❌ `commit_function_changes` needs historical diff logic (Developer B's work) |
| ✅ Enables JIT fetching | ❌ Function lineage requires more engineering |

---

## 11. How This Module Connects to Everything Else

### Upstream Dependencies (What This Module Needs)

```
Module 1 (Repository Management)
└── Provides: bare Git clone on disk at repo.getClonePath()
    └── TreeSitterParserService reads file bytes from this bare clone

Module 2 (Git History Ingestion)
└── Provides: `files` table populated with every file path
    └── parseHeadCommit() looks up each file path in fileCache
    └── Without this, FunctionEntity cannot be linked to its FileEntity
```

**Why don't Modules 3 and 4 need to finish first?**

Module 3 (Classification) only adds labels to existing `commits` rows — it doesn't create new tables or rows that AST parsing depends on. Module 4 (Enrichment) only adds `pull_requests` and `issues` tables. AST parsing only needs the `files` table (from Module 2) and the bare clone on disk (from Module 1). Modules 3 and 4 run **in parallel** with AST parsing — all three launch at the same time from the `onCommitsIngested` callback.

### Downstream Consumers (Who Uses This Data)

**Context Builder / AI (`ContextBuilderService`)**

When an AI answers "what bugs were fixed in the payment system?", it can now say:

> "`processRefund()` in `PaymentService.java` was modified in commit abc123, classified as BUGFIX, linked to Issue #88 'Refunds failing for partial payments', by Alice on 2024-03-15."

Every word of that answer uses data from different modules: function name from Module 5, classification from Module 3, issue link from Module 4.

**Natural Language Query Engine (Developer B)**

Queries like "which functions changed the most in the last 3 months?" become possible once `commit_function_changes` is populated. The function name from `function_entities` joins to the commit history to produce function-level churn metrics.

**Analytics / Hotspot Detection**

Before Module 5: "PaymentService.java was modified 47 times." (file-level churn)  
After Module 5: "`processRefund()` was modified 31 of those 47 times." (function-level churn)

The second insight is dramatically more actionable. A developer or AI can now focus attention on the specific 30-line method, not the entire 500-line file.

**`JitFetcherService`**

The `function_entities` table stores `file_path`, `name`, `start_line`, and `end_line`. At query time, `JitFetcherService` uses `file_path` to find the right file in the Git clone, then uses `start_line`/`end_line` from `function_entities` as a hint (though it re-parses with TreeSitter to be precise). The indexed function metadata makes "fetch the source of `processRefund()`" a fast, targeted operation.

---

## 12. Beginner Questions Answered

### Q: Why not just use regex to find function definitions?

Regex can match patterns in *text*, but it has no understanding of *structure*. Consider:

```java
// This is how processRefund() works: public void processRefund(String id) {
public void processRefund(String id) {
    // Implementation...
}
```

A regex looking for `public void` would match the comment *and* the real function. Worse, if the function signature spans multiple lines, most regex approaches fail. And if there are string literals containing code-like text, regex gets completely confused. 

ASTs know the difference between a comment, a string literal, and an actual declaration — because they understand the grammar.

### Q: What happens if a file is minified or obfuscated?

Minified JavaScript is a single long line — TreeSitter can still parse it (the AST structure doesn't depend on line breaks). Obfuscated code with renamed variables (`a`, `b`, `c`) will still produce function nodes — just with names like `a` instead of `processRefund`. The system will store whatever names the parser finds.

However, the `JitFetcherService` has an explicit guard against minified files:
```java
for (String line : lines) {
    if (line.length() > MAX_LINE_LENGTH) {  // 1000 chars
        log.warn("GUARDRAIL[Heuristic] Blocked: likely minified");
        return null;
    }
}
```

Minified files are blocked from JIT extraction — their content would be useless in an AI prompt anyway.

### Q: What if a language isn't supported?

`supportsExtension()` returns `false`:
```java
if (!universalAstParser.supportsExtension(ext)) continue;
```
Files in unsupported languages (`.md`, `.yaml`, `.json`, `.xml`, `.lock`, Rust, etc.) are simply skipped. No error is thrown, no data is stored — they're transparent to the system.

### Q: Why store line numbers for functions?

Line numbers serve two purposes:

1. **Correlation** — When Module 2 says "lines 45–52 were added in commit X", the system can check: is there a function in `function_entities` with `startLine <= 45` and `endLine >= 52`? If so, that function was likely modified.

2. **JIT code extraction** — `JitFetcherService` uses start/end line numbers as a quick guide to slice the file content and return only the relevant function code to the AI, saving tokens.

### Q: If HEAD changes (new commits are pushed), does everything re-parse?

Yes — but only the HEAD state. When `refreshRepository()` is called:
```java
treeSitterParserService.parseHeadCommit(git.getRepository(), repositoryId);
```

Inside `parseHeadCommit()`, the first thing that happens is:
```java
deleteExistingFunctions(repositoryId);
```

All old function rows are deleted and the table is rebuilt from scratch with the new HEAD. It's a full replacement, not an incremental update.

### Q: What's the difference between a function signature and a function body?

- **Signature**: The declaration part — the "contract" of the function. `public void processRefund(String txId, double amount)`. It tells you the name, parameters, return type, and visibility. It never changes meaning unless the API changes.

- **Body**: The implementation — the `{ ... }` block. This changes frequently as developers fix bugs, add logging, or optimize code.

Only the **signature** is stored in `function_entities`. Why?
- Signatures are compact (one line typically)
- Signatures are stable identifiers — they help you recognize the same function across versions
- Bodies can be thousands of lines — storing them all would be impractical
- The actual body can always be fetched on-demand via JIT when needed

### Q: Why would parsing a very large file crash the JVM?

When TreeSitter parses a file, its C code allocates memory for the AST nodes. For a legitimate 150KB source file, this is a few megabytes — fine. But consider:

- A **pathological file**: deeply nested structures (e.g., 10,000 levels of nested if-statements) force the parser's internal C stack to grow until it overflows — a **stack overflow in C** kills the process immediately
- A **binary file** disguised as `.java`: the parser may try to interpret random bytes as code, creating a massive number of garbage nodes, exhausting heap memory

The **150KB size limit** and **500ms timeout** in `TreeSitterParserService` exist specifically to prevent these scenarios:
```java
if (loader.getSize() > MAX_FILE_SIZE) continue;  // MAX_FILE_SIZE = 150,000 bytes
parser.setTimeoutMicros(500_000L);
```

If either limit is hit, the file is skipped or returns null — not a JVM crash.
