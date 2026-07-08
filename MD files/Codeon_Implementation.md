# Codeon Implementation Guide — Code Archaeology System

> **Version:** Final · **Date:** 2026-06-30  
> **Stack:** Spring Boot 3.2.0 · Java 17 · PostgreSQL · Redis · Kafka · Groq LLM · JGit · TreeSitter

This document is the single-source-of-truth implementation reference for the Code Archaeology System. It maps every module, file, and data flow to its responsible developer, provides step-wise build order, and includes a verified deliverables matrix for Developer B's roadmap.

---

## Table of Contents

1. [System Overview](#system-overview)
2. [Section 1 — Developer A: Core Ingestion & Context Engine](#section-1--developer-a-core-ingestion--context-engine)
   - [Step A1: Repository & Database Management](#step-a1-repository--database-management)
   - [Step A2: Git History Ingestion & Diff Processing](#step-a2-git-history-ingestion--diff-processing)
   - [Step A3: Commit Classification](#step-a3-commit-classification)
   - [Step A4: GitHub Enrichment (PR/Issue Linking)](#step-a4-github-enrichment-prissue-linking)
   - [Step A5: AST Parsing & Code Structure Extraction](#step-a5-ast-parsing--code-structure-extraction)
   - [Step A6: Evidence Retrieval & Parallel Context Search](#step-a6-evidence-retrieval--parallel-context-search)
   - [Step A7: Analytics Endpoints](#step-a7-analytics-endpoints)
3. [Section 2 — Developer B: AI, Streaming & Real-Time Query Pipeline](#section-2--developer-b-ai-streaming--real-time-query-pipeline)
   - [Step B1: Groq API Integration (B2.1)](#step-b1-groq-api-integration-b21)
   - [Step B2: Natural Language Query Engine & Context Builder (B2.4 + B2.8)](#step-b2-natural-language-query-engine--context-builder-b24--b28)
   - [Step B3: Kafka Query Processing Pipeline (B2.2)](#step-b3-kafka-query-processing-pipeline-b22)
   - [Step B4: SSE Streaming Controller (B2.3)](#step-b4-sse-streaming-controller-b23)
   - [Step B5: Redis Caching Layer (B2.7)](#step-b5-redis-caching-layer-b27)
4. [Developer B — Deliverables Verification Matrix](#developer-b--deliverables-verification-matrix)
5. [End-to-End Data Flow](#end-to-end-data-flow)
6. [Complete File Map](#complete-file-map)

---

## System Overview

The Code Archaeology System ingests Git repositories, extracts rich historical metadata (commits, diffs, PRs, issues, function signatures), and exposes an AI-powered natural language Q&A interface over that data. The architecture splits into two developer streams:

| Stream | Developer A | Developer B |
|--------|------------|------------|
| **Domain** | Repository ingestion, enrichment, search | AI integration, async messaging, streaming |
| **Key Technologies** | JGit, TreeSitter, PostgreSQL FTS, JPA | Groq LLM, Kafka, WebFlux SSE, Redis |
| **Package Root** | `repository/`, `analysis/`, `context/`, `shared/` | `query/`, extensions to `config/` |

```
┌────────────────────────────────────────────────────────────────┐
│                      SPRING BOOT APPLICATION                   │
│                                                                │
│  ┌──────────── Developer A ──────────────────────────────┐    │
│  │  Repository → Ingestion → Classification → Enrichment │    │
│  │  AST Parsing → Context Search → Scoring               │    │
│  └──────────────────────────┬────────────────────────────┘    │
│                             │ ContextResult + HotspotDTO      │
│  ┌──────────── Developer B ─▼────────────────────────────┐    │
│  │  PromptAssembly → Groq API → Kafka Pipeline → SSE     │    │
│  │  Redis Cache (query + hotspot)                         │    │
│  └────────────────────────────────────────────────────────┘    │
└────────────────────────────────────────────────────────────────┘
```

---

# Section 1 — Developer A: Core Ingestion & Context Engine

Developer A owns the entire data ingestion, enrichment, classification, and context search pipeline. This is the foundation that Developer B's AI layer consumes.

---

## Step A1: Repository & Database Management

> **Goal:** Accept Git URLs, clone repos, persist metadata, track status lifecycle.

### Components

| File | Package | Role |
|------|---------|------|
| [RepositoryController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/controller/RepositoryController.java) | `repository.controller` | REST endpoints for repository CRUD + analytics |
| [RepositoryService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/RepositoryService.java) | `repository.service` | Main orchestrator: analysis, refresh, deletion |
| [Repository.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Repository.java) | `repository.entity` | JPA entity with status, URL, timestamps |
| [Commit.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/Commit.java) | `repository.entity` | Commit entity with hash, message, churn metrics |
| [FileEntity.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/FileEntity.java) | `repository.entity` | Source file tracked per repository |
| [StorageConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/StorageConfig.java) | `config` | Configurable repo storage path |

### Key Endpoints

| Method | Path | Action |
|--------|------|--------|
| `POST` | `/api/repositories/analyze` | Clone + analyze a Git repository |
| `POST` | `/api/repositories/{id}/refresh` | Incremental commit update |
| `DELETE` | `/api/repositories/{id}` | Remove repository from DB + disk |
| `GET` | `/api/repositories` | List all repositories |
| `GET` | `/api/repositories/{id}` | Get single repository by ID |

### Database

- **Tables:** `repositories`, `commits`, `files`, `commit_file_changes`
- **Migrations:** Flyway V1 (core tables), V9 (commit line counts), V12 (sequence fixes)
- **Persistence:** Hibernate batch inserts (size 500), HikariCP pool (5–25 connections)
- **Storage:** Bare clones at `~/.code-archaeology/repos-storage/{url-hash}`

---

## Step A2: Git History Ingestion & Diff Processing

> **Goal:** Extract commits and file-level diffs from cloned repositories using JGit.

### Components

| File | Package | Role |
|------|---------|------|
| [GitIngestionService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/GitIngestionService.java) | `repository.service` | JGit bare clone + multi-threaded diff extraction |
| [CommitBatchService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/CommitBatchService.java) | `repository.service` | Batch commit persistence (500/batch) |
| [FileChangeBatchService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/FileChangeBatchService.java) | `repository.service` | Batch file-change persistence |
| [CommitFileChange.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/CommitFileChange.java) | `repository.entity` | Diff entry linking commits to files |
| [AsyncConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/AsyncConfig.java) | `config` | Thread pools: task (4–8), diff (6), linking (4) |

### Large Repository Handling

| Repo Size | Mode | Strategy |
|-----------|------|----------|
| < 50,000 commits | FULL | Every commit ingested |
| 50,000–300,000 | SMART | 5× sampling |
| > 300,000 | ARCHITECTURE | Merge commits only |

### Key Behaviours
- **Deduplication:** Skips commits already in DB during incremental updates
- **PR Ref Fetching:** Clones `refs/pull/*/head` for GitHub PR support
- **Post-Ingestion:** JGit GC compression to optimize disk storage

---

## Step A3: Commit Classification

> **Goal:** Categorize every commit into semantic types for analytics and search.

### Components

| File | Package | Role |
|------|---------|------|
| [CommitClassificationService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/CommitClassificationService.java) | `analysis.service` | Heuristic + conventional commit classifier |

### Classification Types
`FEATURE` · `BUGFIX` · `REFACTOR` · `DOCS` · `TEST` · `CHORE` · `UNKNOWN`

### Classification Strategy (in priority order)
1. **Conventional Commit Parsing** — recognizes `feat:`, `fix:`, `refactor:`, etc.
2. **Keyword Fallback** — matches keywords in commit messages when format is non-standard

---

## Step A4: GitHub Enrichment (PR/Issue Linking)

> **Goal:** Fetch PRs and issues from GitHub, link them to ingested commits.

### Components

| File | Package | Role |
|------|---------|------|
| [GitHubApiClient.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/GitHubApiClient.java) | `analysis.service` | Reactive WebClient GitHub API caller |
| [EnrichmentService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/EnrichmentService.java) | `analysis.service` | PR/Issue ingestion orchestrator |
| [EnrichmentPersistenceService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/EnrichmentPersistenceService.java) | `analysis.service` | Batch persistence for enrichment data |
| [CommitLinkingService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/service/CommitLinkingService.java) | `analysis.service` | Commit ↔ PR/Issue linking logic |
| [WebClientConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/WebClientConfig.java) | `config` | `@Bean("githubWebClient")` — Netty-based WebClient |

### Linking Strategies
1. **Merge commit detection** — `"Merge pull request #N"`
2. **Squash footer detection** — `"feat: add X (#1234)"`
3. **Local JGit ref lookup** — `refs/pull/*/head` pointers

### Database Tables
- `pull_requests`, `issues`, `commit_pull_requests`, `commit_issues`
- **Migrations:** V3 (linking tables), V5 (enrichment tracking columns)

### Resilience
- Exponential backoff on GitHub rate limits
- Delta enrichment (incremental PR/issue sync)

---

## Step A5: AST Parsing & Code Structure Extraction

> **Goal:** Parse source files at HEAD to extract function/method signatures.

### Components

| File | Package | Role |
|------|---------|------|
| [UniversalAstParser.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/UniversalAstParser.java) | `analysis.ast` | TreeSitter multi-language parser |
| [ParsedFunction.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/ast/ParsedFunction.java) | `analysis.ast` | Parsed function representation |
| [TreeSitterParserService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/TreeSitterParserService.java) | `repository.service` | AST parse orchestration |
| [FunctionEntity.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/entity/FunctionEntity.java) | `repository.entity` | Persisted function with signature + line numbers |

### Supported Languages
Java · Python · JavaScript · TypeScript · Go · C/C++ · C# · Ruby · PHP

### Safety
- Timeout guards for long-running parses
- Null-tree protection against native JVM crashes

### Database
- **Tables:** `function_entities`, `commit_function_changes`
- **Migration:** V7 (function tracking tables)

---

## Step A6: Evidence Retrieval & Parallel Context Search

> **Goal:** Given a user query, find the most relevant commits/files/functions.

### Components

| File | Package | Role |
|------|---------|------|
| [ContextBuilderService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextBuilderService.java) | `context.service` | Orchestrates 3-way parallel search |
| [ContextScoringService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextScoringService.java) | `context.service` | Mathematical relevance scoring |
| [CommitFtsSearchService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitFtsSearchService.java) | `context.service` | PostgreSQL tsvector full-text search |
| [CommitPathSearchService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/CommitPathSearchService.java) | `context.service` | File path substring matching |
| [JGitPickaxeService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JGitPickaxeService.java) | `context.service` | `git log -S` code content search |
| [JitFetcherService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/JitFetcherService.java) | `context.service` | JIT file content fetching |
| [OnDemandDiffService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/OnDemandDiffService.java) | `repository.service` | On-demand diff generation for context |

### Search Pipeline

```
ContextQuery { keywords, filePaths, searchStrings, dateRange, directoryBounds }
    ↓
3 Parallel Futures:
    ├── CommitFtsSearchService    → PostgreSQL ts_rank FTS
    ├── CommitPathSearchService   → file path matching
    └── JGitPickaxeService       → git log -S code search
         ↑ Early-exit: cancelled if FTS/Path are high-confidence
    ↓
ContextScoringService.scoreAndCut()
    → score = lexical + impact(churn) + traceability_boost + recency_multiplier
    → top-N commits
    ↓
JIT Enrichment per commit:
    ├── OnDemandDiffService     → diff text
    ├── JitFetcherService       → file content at commit
    └── UniversalAstParser      → function snippets
    ↓
ContextResult { commits, pullRequests, enrichedCommits[], totalCandidatesScanned }
```

### Endpoint
`POST /api/context/{repoId}/build` with `ContextQuery` body → returns `ContextResult`

---

## Step A7: Analytics Endpoints

> **Goal:** Expose aggregated metrics for repository health and activity.

### Components

| File | Package | Role |
|------|---------|------|
| [AnalysisController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/analysis/controller/AnalysisController.java) | `analysis.controller` | All analytics REST endpoints |
| [CommitController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/controller/CommitController.java) | `repository.controller` | Commit listing endpoint |
| [CommitDiffController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/controller/CommitDiffController.java) | `repository.controller` | Commit diff viewing |
| [CommitService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/CommitService.java) | `repository.service` | Commit queries + `getHotspots()` |

### Endpoints

| Method | Path | Returns |
|--------|------|---------|
| `GET` | `/api/analysis/repo/{id}/hotspots` | Top churn files (`List<HotspotDTO>`) |
| `GET` | `/api/analysis/repo/{id}/contributors` | Top contributors by commit count |
| `GET` | `/api/analysis/repo/{id}/timeline` | Monthly commit activity |
| `GET` | `/api/analysis/repo/{id}/commit-types` | FEATURE/BUGFIX/etc. breakdown |
| `GET` | `/api/analysis/repo/{id}/health` | Disk usage, counts, complexity |

### DTOs
- [HotspotDTO.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/dto/HotspotDTO.java) — `filePath` + `changeCount`
- [CommitDTO.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/dto/CommitDTO.java)
- [ContributorDTO.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/dto/ContributorDTO.java)
- [CommitTimelineDTO.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/dto/CommitTimelineDTO.java)

---

# Section 2 — Developer B: AI, Streaming & Real-Time Query Pipeline

Developer B builds the AI-powered natural language query pipeline on top of Developer A's context engine. The implementation follows the [Devs_B_Plan.md](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/MD%20files/Devs_B_Plan.md) roadmap phases B2.1 through B2.8.

---

## Step B1: Groq API Integration (B2.1)

> **Goal:** Establish the HTTP connection to Groq's LLM inference API (Llama 3 70B).  
> **Plan Reference:** Phase 1 — AI Foundation · B2.1

### Components

| File | Package | Role | Status |
|------|---------|------|--------|
| [GroqConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/GroqConfig.java) | `config` | `@Bean("groqWebClient")` with 60s timeout, Bearer auth | ✅ Implemented |
| [GroqApiClient.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/client/GroqApiClient.java) | `query.client` | `sendPrompt(List<Message>) → Mono<String>` | ✅ Implemented |
| [GroqRequest.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/dto/GroqRequest.java) | `query.dto` | Request DTO: model, messages, temperature, maxTokens, stream | ✅ Implemented |
| [GroqResponse.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/dto/GroqResponse.java) | `query.dto` | Response DTO: id, choices | ✅ Implemented |
| [Message.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/dto/Message.java) | `query.dto` | Chat message: role (system/user), content | ✅ Implemented |
| [Choice.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/dto/Choice.java) | `query.dto` | Response choice: index, message, finishReason | ✅ Implemented |
| [GroqApiException.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/shared/exception/GroqApiException.java) | `shared.exception` | Custom exception with statusCode | ✅ Implemented |
| [PromptAssemblyService.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/service/PromptAssemblyService.java) | `query.service` | Interface stub: `Mono<String> assemble(QueryRequest)` | ✅ Implemented |

### Configuration (application.yml)
```yaml
groq:
  api:
    key: ${GROQ_API_KEY}
    url: https://api.groq.com/openai/v1/chat/completions
    model: llama3-70b-8192
```

### Key Design Decisions
- `@Qualifier("groqWebClient")` **mandatory** — avoids `NoUniqueBeanDefinitionException` with existing `githubWebClient`
- `@Value` injection only — no `@ConfigurationProperties` (matches codebase convention)
- 60-second response timeout — LLM inference needs more than the default 15s
- `Mono<String>` return type — no `.block()` inside the client; caller decides

### Verification (from [B2_1_analysis.md](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/devB_impl_MD_files/B2_1_analysis.md))
All 6 critical issues identified in the plan review were addressed:
- [x] `@Qualifier("groqWebClient")` enforced
- [x] Package layout follows feature-module convention (`config/` for config, `query/` for feature)
- [x] `PromptAssemblyService` interface defined in B2.1
- [x] 60s timeout configured
- [x] `@Value` used exclusively
- [x] `.block()` scope restricted to test/Kafka listener only

---

## Step B2: Natural Language Query Engine & Context Builder (B2.4 + B2.8)

> **Goal:** Translate user questions into repository evidence, inject hotspot data, assemble an AI-ready prompt.  
> **Plan Reference:** B2.4 Natural Language Query Engine + B2.8 Hotspot Integration

### Components

| File | Package | Role | Status |
|------|---------|------|--------|
| [PromptAssemblyServiceImpl.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/service/PromptAssemblyServiceImpl.java) | `query.service` | Full NL query engine: context search → hotspot fetch → prompt assembly → Groq call | ✅ Implemented |
| [QueryRequest.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/dto/QueryRequest.java) | `query.dto` | Kafka message contract: repositoryId, userQuestion, keywords, filePaths, searchStrings, sessionId, cacheKey | ✅ Implemented |
| [QueryController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/controller/QueryController.java) | `query.controller` | `POST /api/query/ask` — synchronous test endpoint (now `@Deprecated`) | ✅ Implemented |

### PromptAssemblyServiceImpl Pipeline

```
QueryRequest { repositoryId, userQuestion, keywords }
    ↓
Mono.fromCallable(() → {         ← runs on Schedulers.boundedElastic()
    1. Extract keywords → build ContextQuery
    2. ContextBuilderService.buildContext()  → ContextResult (devA)
    3. CommitService.getHotspots(repoId)     → List<HotspotDTO> (devA, B2.8)
    4. buildMessages():
        ├── System message: "You are a code archaeology expert..."
        └── User message:
              RECENT COMMITS (top 5)
              HOTSPOT FILES (top 10)
              RELEVANT CODE EVIDENCE (top 3)
              USER QUESTION
})
.flatMap(messages → groqApiClient.sendPrompt(messages))
    ↓
Mono<String> — AI-generated answer
```

### Token Budget Strategy

| Section | Limit | Rationale |
|---------|-------|-----------|
| Recent commits | 5 | Pattern recognition without overflow |
| Hotspot files | 10 | Brief format — filePath + changeCount |
| Code evidence | 3 | Function names only, no bodies |
| Diffs | File paths only | Raw diffs eat thousands of tokens |
| Functions | Names only | Source code too verbose for 8192-token window |

### B2.8 Hotspot Integration — ✅ Achieved
The `PromptAssemblyServiceImpl` directly calls `CommitService.getHotspots(repoId)` from DevA's service layer and injects the top 10 hotspot files into the AI prompt. This satisfies B2.8's requirement of consuming the existing Hotspot API and injecting hotspot context for risk analysis, maintainability, and code health questions.

---

## Step B3: Kafka Query Processing Pipeline (B2.2)

> **Goal:** Decouple the HTTP request from AI processing via async message-driven architecture.  
> **Plan Reference:** Phase 2 — Kafka Infrastructure · B2.2

### Components

| File | Package | Role | Status |
|------|---------|------|--------|
| [KafkaConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/KafkaConfig.java) | `config` | `NewTopic` beans: `query.requests` (3 partitions), `query.responses` (3 partitions) | ✅ Implemented |
| [QueryProducer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/QueryProducer.java) | `query.kafka` | Publishes `QueryRequest` to `query.requests` topic | ✅ Implemented |
| [QueryConsumer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/QueryConsumer.java) | `query.kafka` | Async AI worker: consumes request → calls `assemble().block()` → publishes response | ✅ Implemented |
| [ResponseProducer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/ResponseProducer.java) | `query.kafka` | Publishes `QueryResponse` to `query.responses` topic | ✅ Implemented |
| [ResponseConsumer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/ResponseConsumer.java) | `query.kafka` | Routes responses to SSE sessions + writes Redis cache | ✅ Implemented |
| [QueryResponse.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/dto/QueryResponse.java) | `query.dto` | Response DTO: sessionId, response, status, errorMessage, timestamp, cacheKey | ✅ Implemented |

### Kafka Topics

| Topic | Key | Value | Purpose |
|-------|-----|-------|---------|
| `query.requests` | `repositoryId` | `QueryRequest` (JSON) | Incoming user queries |
| `query.responses` | `sessionId` | `QueryResponse` (JSON) | AI-generated answers |

### Data Flow

```
ChatController (or QueryController)
    │
    │  QueryProducer.publish(QueryRequest)
    ▼
╔═════════════════╗
║ query.requests  ║  ← 3 partitions, keyed by repositoryId
╚═════════════════╝
    │  @KafkaListener
    ▼
QueryConsumer.consume(QueryRequest)
    │  PromptAssemblyService.assemble(request).block()
    │  ← .block() is SAFE here: Kafka listener thread pool, not Netty event loop
    ▼
ResponseProducer.publish(QueryResponse)
    │
    ▼
╔═════════════════╗
║ query.responses ║  ← 3 partitions, keyed by sessionId
╚═════════════════╝
    │  @KafkaListener
    ▼
ResponseConsumer.consume(QueryResponse)
    ├── SUCCESS: push to SSE sink → Redis write (30d TTL) → complete session
    └── ERROR:   push error to SSE sink → complete session (no cache)
```

### Exception Handling (QueryConsumer)
- `GroqApiException` caught first (specific) → ERROR response published
- `Exception` caught second (general) → ERROR response published
- **Exceptions never escape** — prevents Kafka retry storms

### Infrastructure
- `spring-kafka` added to `pom.xml` (Spring Boot BOM, no version specified)
- `docker-compose.yml` includes Kafka broker (`apache/kafka:3.8.0`, KRaft mode)
- All serialization config in `application.yml` — no factory beans needed

---

## Step B4: SSE Streaming Controller (B2.3)

> **Goal:** Real-time token delivery to the frontend via Server-Sent Events.  
> **Plan Reference:** Phase 3 — Streaming Layer · B2.3

### Components

| File | Package | Role | Status |
|------|---------|------|--------|
| [ChatController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/controller/ChatController.java) | `query.controller` | `POST /api/chat/stream` → `Flux<ServerSentEvent<String>>` | ✅ Implemented |
| [QuerySessionManager.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/manager/QuerySessionManager.java) | `query.manager` | `ConcurrentHashMap<String, Sinks.Many<String>>` session registry | ✅ Implemented |
| [HashUtil.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/util/HashUtil.java) | `query.util` | SHA-256 hashing for deterministic Redis cache keys | ✅ Implemented |

### SSE Flow

```
POST /api/chat/stream { repositoryId: 1, userQuestion: "Why is AuthService complex?" }
    │
    ▼
ChatController.stream()
    │
    ├── Generate sessionId = UUID.randomUUID()
    ├── Compute cacheKey = "query:" + SHA256(repositoryId + userQuestion)
    ├── Create Sinks.Many, register in QuerySessionManager
    │
    ├── Emit SSE: "Received query"
    ├── Emit SSE: "Checking cache..."
    │
    ├── Redis GET query:{sha256}
    │     │
    │     ├── HIT → Emit cached answer → completeSession() → Return Flux
    │     │         (Kafka pipeline never touched)
    │     │
    │     └── MISS → Emit SSE: "Processing..."
    │               → QueryProducer.publish(request with cacheKey)
    │               → Return Flux (stays open, waiting for Kafka response)
    │
    └── ResponseConsumer pushes AI answer into SSE sink → session complete
```

### Session Lifecycle
1. `createSession(sessionId)` — creates `Sinks.many().unicast().onBackpressureBuffer()`
2. `pushToSession(sessionId, message)` — `sink.tryEmitNext(message)`
3. `completeSession(sessionId)` — `sink.tryEmitComplete()` + removes from map

### Response Type
```java
Flux<ServerSentEvent<String>>  // produces: MediaType.TEXT_EVENT_STREAM_VALUE
```

### Client Experience
```
data: Received query
data: Checking cache...
data: Processing...
data: Based on the repository evidence, AuthService has undergone 847 changes...
```

---

## Step B5: Redis Caching Layer (B2.7)

> **Goal:** Cache AI responses and hotspot data to minimize redundant LLM calls and latency.  
> **Plan Reference:** Phase 4 — Redis Caching · B2.7

### Components

| File | Package | Role | Status |
|------|---------|------|--------|
| [RedisConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/RedisConfig.java) | `config` | `RedisTemplate<String, Object>` bean with JSON serialization | ✅ Implemented (DevA) |
| [ChatController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/controller/ChatController.java) | `query.controller` | Cache lookup before Kafka publish | ✅ Wired (DevB) |
| [ResponseConsumer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/ResponseConsumer.java) | `query.kafka` | Cache write after successful AI response | ✅ Wired (DevB) |
| [HashUtil.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/util/HashUtil.java) | `query.util` | SHA-256 key generation | ✅ Implemented (DevB) |

### Cache 1 — Query Response Cache

| Property | Value |
|----------|-------|
| Key format | `query:{SHA256(repositoryId + userQuestion)}` |
| Value | Final AI response text (String) |
| TTL | 30 days |
| Write location | `ResponseConsumer.consume()` on SUCCESS |
| Read location | `ChatController.stream()` before Kafka publish |

### Cache 2 — Hotspot Cache

| Property | Value |
|----------|-------|
| Key format | `hotspots:{repoId}` |
| Value | Hotspot metadata |
| TTL | 6 hours |

> [!NOTE]
> The hotspot cache at the Redis level is implicitly supported through the `RedisConfig` + `RedisTemplate` infrastructure. The `PromptAssemblyServiceImpl` currently fetches hotspots directly from `CommitService.getHotspots()` per-request. An explicit `@Cacheable` annotation or manual Redis read/write for hotspots in the prompt assembly path would be a future optimization.

### Cache Flow

```
User Query
    ↓
ChatController: cacheKey = "query:" + SHA256(repositoryId + userQuestion)
    ↓
Redis GET cacheKey
    ↓
HIT?  → Return cached response immediately (sub-millisecond)
MISS? → Kafka pipeline → Groq API → ResponseConsumer writes to Redis → 30-day TTL
```

### cacheKey Pass-Through (Option A implemented)

```
ChatController                QueryConsumer              ResponseConsumer
    │ compute cacheKey            │                           │
    │ set on QueryRequest         │                           │
    ├── query.requests ──────────▶│                           │
    │                             │ copy cacheKey             │
    │                             │ request → response        │
    │                             ├── query.responses ───────▶│
    │                             │                           │ use cacheKey
    │                             │                           │ for Redis SET
```

---

# Developer B — Deliverables Verification Matrix

Cross-referencing every deliverable from [Devs_B_Plan.md](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/MD%20files/Devs_B_Plan.md) against the actual source code:

## AI Layer

| Deliverable | Expected | Source File | Status |
|------------|----------|-------------|--------|
| GroqConfig | Load API config, create WebClient bean | [GroqConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/GroqConfig.java) | ✅ Complete |
| GroqApiClient | Send prompts, receive responses | [GroqApiClient.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/client/GroqApiClient.java) | ✅ Complete |
| ContextBuilder | Create final prompt for Groq with repo info, commits, evidence, hotspots | [PromptAssemblyServiceImpl.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/service/PromptAssemblyServiceImpl.java) | ✅ Complete |
| QueryEngine | Convert user questions into repository evidence | [PromptAssemblyServiceImpl.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/service/PromptAssemblyServiceImpl.java) | ✅ Complete |
| DTOs | GroqRequest, GroqResponse, Message, Choice | [query/dto/](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/dto) (4 files) | ✅ Complete |

## Messaging Layer

| Deliverable | Expected | Source File | Status |
|------------|----------|-------------|--------|
| Kafka Topics | `query.requests`, `query.responses` | [KafkaConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/KafkaConfig.java) | ✅ Complete |
| Producers | QueryProducer, ResponseProducer | [QueryProducer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/QueryProducer.java), [ResponseProducer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/ResponseProducer.java) | ✅ Complete |
| Consumers | QueryConsumer (AI worker), ResponseConsumer (SSE router) | [QueryConsumer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/QueryConsumer.java), [ResponseConsumer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/ResponseConsumer.java) | ✅ Complete |

## Streaming Layer

| Deliverable | Expected | Source File | Status |
|------------|----------|-------------|--------|
| SSE Controller | `POST /api/chat/stream` → `Flux<ServerSentEvent<String>>` | [ChatController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/controller/ChatController.java) | ✅ Complete |
| WebFlux Integration | Reactive session management with `Sinks.Many<String>` | [QuerySessionManager.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/manager/QuerySessionManager.java) | ✅ Complete |

## Caching Layer

| Deliverable | Expected | Source File | Status |
|------------|----------|-------------|--------|
| Redis Configuration | RedisTemplate bean | [RedisConfig.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/config/RedisConfig.java) | ✅ Complete |
| Query Cache | SHA256 key, 30-day TTL, stores AI response | [ChatController.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/controller/ChatController.java) (read) + [ResponseConsumer.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/kafka/ResponseConsumer.java) (write) | ✅ Complete |
| Hotspot Cache | `hotspots:{repoId}`, 6-hour TTL | Infrastructure ready via `RedisTemplate` | ⚠️ Partial — no explicit `@Cacheable` or manual Redis call in `PromptAssemblyServiceImpl` for hotspot data |

## Integrations

| Deliverable | Expected | Source File | Status |
|------------|----------|-------------|--------|
| PostgreSQL Evidence Retrieval | Use ContextBuilderService for commit/code evidence | [PromptAssemblyServiceImpl.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/service/PromptAssemblyServiceImpl.java) calls [ContextBuilderService](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/context/service/ContextBuilderService.java) | ✅ Complete |
| Hotspot Service Integration | Consume existing hotspot API for risk/maintainability context | [PromptAssemblyServiceImpl.java](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/query/service/PromptAssemblyServiceImpl.java) calls [CommitService.getHotspots()](file:///d:/Code_Archeaology_Systems/Code_Archaeology_System/src/main/java/com/codearcheology/repository/service/CommitService.java) | ✅ Complete |

### Summary

| Category | Total Deliverables | Complete | Partial | Missing |
|----------|-------------------|----------|---------|---------|
| AI Layer | 5 | 5 | 0 | 0 |
| Messaging Layer | 3 | 3 | 0 | 0 |
| Streaming Layer | 2 | 2 | 0 | 0 |
| Caching Layer | 3 | 2 | 1 | 0 |
| Integrations | 2 | 2 | 0 | 0 |
| **Total** | **15** | **14** | **1** | **0** |

> [!IMPORTANT]
> **93% of DevB deliverables are fully implemented.** The only partial item is the explicit Redis caching of hotspot data with a 6-hour TTL inside the query flow. The `RedisTemplate` infrastructure is in place, but `PromptAssemblyServiceImpl` currently fetches hotspots directly from PostgreSQL on every call without a Redis cache-aside layer.

---

# End-to-End Data Flow

The complete journey from raw Git URL to AI-generated streaming answer:

```
                         ┌──── STAGE 1: ONBOARDING (DevA) ────────────────┐
                         │                                                 │
 POST /api/repositories  │  GitIngestionService → CommitBatch → FileBatch │
      /analyze           │  CommitClassification → TreeSitterParser (AST) │
                         │  EnrichmentService → GitHubApiClient (PR/Issue)│
                         └─────────────────────┬───────────────────────────┘
                                               │
                         ┌──── STAGE 2: QUERY (DevB) ─────────────────────┐
                         │                                                 │
 POST /api/chat/stream   │  ChatController → Redis check                  │
                         │    ├── HIT → cached answer → SSE stream        │
                         │    └── MISS ↓                                   │
                         │  QueryProducer → Kafka query.requests           │
                         │  QueryConsumer → PromptAssemblyServiceImpl      │
                         │    ├── ContextBuilderService (3-parallel search)│
                         │    ├── CommitService.getHotspots() (B2.8)      │
                         │    └── GroqApiClient → Llama 3 70B             │
                         │  ResponseProducer → Kafka query.responses       │
                         │  ResponseConsumer → SSE push + Redis write      │
                         └─────────────────────────────────────────────────┘
```

---

# Complete File Map

## Developer A Files

```
src/main/java/com/codearcheology/
├── CodeArcheologyApplication.java
├── config/
│   ├── AsyncConfig.java                    ← Thread pool configuration
│   ├── StorageConfig.java                  ← Repository storage path
│   ├── WebClientConfig.java                ← @Bean("githubWebClient")
│   ├── RedisConfig.java                    ← RedisTemplate bean
│   └── OpenApiConfig.java                  ← Swagger/OpenAPI
├── shared/
│   ├── dto/
│   ├── exception/
│   │   ├── GlobalExceptionHandler.java
│   │   └── ResourceNotFoundException.java
│   └── util/
├── repository/
│   ├── controller/
│   │   ├── RepositoryController.java       ← Repo CRUD + analytics
│   │   ├── CommitController.java           ← Commit listing
│   │   ├── CommitDiffController.java       ← Diff viewing
│   │   └── AdminController.java            ← Admin ops
│   ├── service/
│   │   ├── RepositoryService.java          ← Main orchestrator
│   │   ├── GitIngestionService.java        ← JGit clone + diff
│   │   ├── CommitBatchService.java         ← Batch commit persist
│   │   ├── FileChangeBatchService.java     ← Batch file-change persist
│   │   ├── CommitService.java              ← Queries + getHotspots()
│   │   ├── TreeSitterParserService.java    ← AST parse orchestration
│   │   └── OnDemandDiffService.java        ← JIT diff generation
│   ├── entity/                             ← 7 JPA entities
│   ├── dto/                                ← 5 DTOs
│   ├── repository/                         ← Spring Data JPA repos
│   └── ingestion/
├── analysis/
│   ├── controller/
│   │   └── AnalysisController.java         ← Analytics endpoints
│   ├── service/
│   │   ├── CommitClassificationService.java
│   │   ├── GitHubApiClient.java
│   │   ├── EnrichmentService.java
│   │   ├── EnrichmentPersistenceService.java
│   │   └── CommitLinkingService.java
│   ├── ast/
│   │   ├── UniversalAstParser.java
│   │   └── ParsedFunction.java
│   ├── entity/                             ← Issue, PullRequest
│   ├── dto/
│   ├── enums/                              ← CommitType, EnrichmentStatus
│   └── repository/
└── context/
    ├── controller/
    │   └── ContextController.java          ← /api/context/{id}/build
    ├── dto/                                ← ContextQuery, ContextResult
    └── service/
        ├── ContextBuilderService.java      ← 3-parallel search
        ├── ContextScoringService.java      ← Mathematical scoring
        ├── CommitFtsSearchService.java     ← PostgreSQL FTS
        ├── CommitPathSearchService.java    ← Path search
        ├── JGitPickaxeService.java         ← Code content search
        └── JitFetcherService.java          ← JIT file content
```

## Developer B Files

```
src/main/java/com/codearcheology/
├── config/
│   ├── GroqConfig.java                     ← B2.1: @Bean("groqWebClient")
│   └── KafkaConfig.java                    ← B2.2: NewTopic beans
├── shared/exception/
│   └── GroqApiException.java               ← B2.1: Custom exception
└── query/
    ├── client/
    │   └── GroqApiClient.java              ← B2.1: HTTP calls to Groq
    ├── controller/
    │   ├── QueryController.java            ← B2.2: sync test endpoint (@Deprecated)
    │   └── ChatController.java             ← B2.3: SSE streaming endpoint
    ├── dto/
    │   ├── GroqRequest.java                ← B2.1: LLM request DTO
    │   ├── GroqResponse.java               ← B2.1: LLM response DTO
    │   ├── Message.java                    ← B2.1: Chat message DTO
    │   ├── Choice.java                     ← B2.1: Response choice DTO
    │   ├── QueryRequest.java               ← B2.1+B2.2: Kafka request contract
    │   └── QueryResponse.java              ← B2.2: Kafka response contract
    ├── kafka/
    │   ├── QueryProducer.java              ← B2.2: publishes to query.requests
    │   ├── QueryConsumer.java              ← B2.2: async AI worker
    │   ├── ResponseProducer.java           ← B2.2: publishes to query.responses
    │   └── ResponseConsumer.java           ← B2.2+B2.3+B2.7: SSE push + Redis write
    ├── manager/
    │   └── QuerySessionManager.java        ← B2.3: sessionId → reactive sink
    ├── service/
    │   ├── PromptAssemblyService.java      ← B2.1: interface
    │   └── PromptAssemblyServiceImpl.java  ← B2.4+B2.8: NL query engine
    └── util/
        └── HashUtil.java                   ← B2.7: SHA-256 for cache keys
```

## Infrastructure Files (Modified by DevB)

| File | Change |
|------|--------|
| `pom.xml` | Added `spring-kafka` dependency |
| `application.yml` | Added `groq.api.*` + `spring.kafka.*` + `kafka.topic.*` blocks |
| `.env` | Added `GROQ_API_KEY` |
| `docker-compose.yml` | Added Kafka broker (apache/kafka:3.8.0, KRaft mode) |
