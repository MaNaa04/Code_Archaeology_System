# DevA Codebase Reference — Pre-DevB Implementation

## 1. ContextBuilderService — Current State

**File**: [`ContextBuilderService.java`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextBuilderService.java)

### Class Signature

```java
@Service @Slf4j @RequiredArgsConstructor
public class ContextBuilderService {
    private final CommitFtsSearchService ftsSearch;
    private final CommitPathSearchService pathSearch;
    private final JGitPickaxeService pickaxeSearch;
    private final ContextScoringService scoringService;
    private final OnDemandDiffService onDemandDiffService;
    private final JitFetcherService jitFetcherService;
    private final UniversalAstParser universalAstParser;

    public ContextResult buildContext(Long repositoryId, ContextQuery query)
}
```

### What it already assembles (pipeline)

| Step | What happens |
|------|-------------|
| 1 | Runs **3 parallel search futures**: FTS (ts_rank), Path search, JGit Pickaxe |
| 2 | **Early-exit optimisation**: cancels Pickaxe if Postgres results are high-confidence |
| 3 | Merges all `ScoredCommit` lists → `scoringService.scoreAndCut()` → top-N commits |
| 4 | **JIT enrichment** (parallel stream): for each top commit → fetches diff via `OnDemandDiffService`, fetches file content via `JitFetcherService`, runs `UniversalAstParser` to extract `ParsedFunction` snippets |
| 5 | Returns a `ContextResult` containing: `commits`, `pullRequests`, `totalCandidatesScanned`, `enrichedCommits` |

### ContextQuery (input)
```java
List<String> keywords
List<String> filePaths
List<String> searchStrings
LocalDateTime dateFrom / dateTo
List<String> directoryBounds
```

### ContextResult (output)
```java
List<ScoredCommit> commits
List<ScoredPullRequest> pullRequests
int totalCandidatesScanned
List<CommitContext> enrichedCommits   // nested: ScoredCommit + List<FileDiff> + List<FunctionSnippet>
```

> [!NOTE]
> DevB needs to add hotspot data and Groq prompt assembly **after** this pipeline completes. The natural extension point is either (a) inject into `buildContext()` after line 114 (`result.setEnrichedCommits(enriched)`) or (b) create a **new service that wraps/delegates** to `ContextBuilderService` and post-processes the result.

---

## 2. Hotspot Service — Existing API

### Service: [`CommitService.getHotspots()`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/CommitService.java#L47-L49)

```java
// CommitService (package: com.codearcheology.repository.service)
public List<HotspotDTO> getHotspots(Long repoId)
```

**Returns**: ordered `List<HotspotDTO>` (DESC by change volume — highest-churn files first)

### DTO: [`HotspotDTO`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/dto/HotspotDTO.java)

```java
@Data @AllArgsConstructor
public class HotspotDTO {
    private String filePath;    // e.g. "src/main/java/com/Foo.java"
    private Long   changeCount; // sum(linesAdded + linesDeleted) across all commits
}
```

### Under the hood — JPQL query: [`CommitFileChangeRepository`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/repository/CommitFileChangeRepository.java)

```sql
SELECT filePath, SUM(linesAdded + linesDeleted)
FROM CommitFileChange JOIN file
WHERE file.repositoryId = :repositoryId
GROUP BY filePath
ORDER BY SUM DESC
```

### REST endpoint (already wired)
```
GET /api/analysis/repo/{repoId}/hotspots  →  ResponseEntity<List<HotspotDTO>>
```
**Controller**: [`AnalysisController`](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/controller/AnalysisController.java#L103-L108)

---

## 3. Package Structure

**Base group ID**: `com.codearcheology`  
**Artifact ID**: `code-archaeology`  
**Java**: 17, **Spring Boot**: 3.2.0

### Module layout — **feature-layered hybrid** (feature package → sub-layers inside)

```
com.codearcheology/
├── analysis/               ← Git/GitHub analysis feature
│   ├── ast/
│   ├── controller/         ← AnalysisController
│   ├── dto/
│   ├── entity/             ← Issue, PullRequest
│   ├── enums/
│   ├── repository/
│   └── service/            ← CommitClassificationService, CommitLinkingService,
│                              EnrichmentService, GitHubApiClient
├── context/                ← Context-building feature (devA's main domain)
│   ├── controller/         ← ContextController
│   ├── dto/                ← ContextQuery, ContextResult, ScoredCommit, ScoredPullRequest
│   └── service/            ← ContextBuilderService, CommitFtsSearchService,
│                              CommitPathSearchService, JGitPickaxeService,
│                              ContextScoringService, JitFetcherService
├── repository/             ← Repository/commit storage feature
│   ├── controller/
│   ├── dto/                ← CommitDTO, HotspotDTO, ContributorDTO, CommitTimelineDTO...
│   ├── entity/
│   ├── ingestion/
│   ├── repository/         ← JPA repos (CommitRepository, CommitFileChangeRepository...)
│   └── service/            ← CommitService (getHotspots lives here)
├── config/                 ← AsyncConfig, RedisConfig, WebClientConfig, OpenApiConfig, StorageConfig
├── shared/                 ← Cross-cutting DTOs, exceptions, utils
│   ├── dto/                ← CommitDiffDTO
│   ├── exception/
│   └── util/
└── CodeArcheologyApplication.java
```

> [!IMPORTANT]
> DevB's new packages should follow this pattern — pick a feature name (e.g. `groq` or `ai`) and add `controller/`, `dto/`, `service/` sub-packages inside it.

---

## 4. Existing Dependencies in pom.xml

| Dependency | Present? | Notes |
|-----------|---------|-------|
| `spring-boot-starter-web` | ✅ Yes | Servlet MVC stack |
| `spring-boot-starter-webflux` | ✅ Yes | Already added (for `WebClient`) |
| `spring-boot-starter-data-redis` | ✅ Yes | Redis already wired; `RedisConfig.java` exists |
| `spring-boot-starter-data-jpa` | ✅ Yes | JPA + Hibernate |
| `spring-kafka` | ❌ **NOT present** | Must be added if devB needs Kafka |
| `javaparser-core` 3.25.10 | ✅ Yes | AST parsing |
| `tree-sitter` + language grammars | ✅ Yes | Multi-language AST (Java, Python, JS, TS, Go, Rust, C++, C#, Ruby, PHP) |
| `flyway-core` | ✅ Yes | DB migrations |
| `postgresql` | ✅ Yes | Runtime |
| `lombok` 1.18.30 | ✅ Yes | Provided scope |
| `springdoc-openapi` 2.5.0 | ✅ Yes | Swagger UI |
| `spring-dotenv` 4.0.0 | ✅ Yes | `.env` file support |
| `org.eclipse.jgit` 6.9.0 | ✅ Yes | Git operations |
| `spring-boot-starter-test` | ✅ Yes | Test scope |

> [!WARNING]
> `spring-kafka` is **absent** — devB will need to add it to `pom.xml` if the plan involves Kafka event streaming.
> Both `spring-boot-starter-webflux` and `spring-boot-starter-data-redis` are already present — no additions needed for those.
