# Code Archaeology System - Technical Documentation

## Project Overview

The Code Archaeology System is a Spring Boot application designed to analyze Git repositories and provide intelligent code context for AI-assisted development. It ingests repository history, extracts metadata, and offers APIs for searching and understanding code evolution.

**Primary Purpose:** Enable developers and AI agents to quickly understand code history, identify relevant commits, and retrieve contextual information about changes without manually browsing Git history.

---

## Core Capabilities

### 1. Repository Management
- **Repository Analysis**: Clone and analyze Git repositories via HTTP API endpoint (`POST /api/repositories/analyze`)
- **Incremental Refresh**: Update existing repositories with new commits without full re-ingestion (`POST /api/repositories/{id}/refresh`)
- **Repository Deletion**: Remove repositories from database and disk (`DELETE /api/repositories/{id}` and `/cleanup` endpoints)
- **Repository Listing**: Retrieve all repositories or a specific repository by ID
- **Status Tracking**: Real-time status monitoring (PROCESSING, COMPLETED, FAILED, UPDATING)

### 2. Git History Ingestion
- **JGit-based Cloning**: Bare repository cloning with support for GitHub PR references (`refs/pull/*/head`)
- **Parallel Diff Processing**: Multi-threaded commit diff extraction with configurable thread pools
- **Deduplication**: Skip commits already stored in database during incremental updates
- **Large Repository Handling**: Adaptive ingestion modes:
  - FULL: < 50,000 commits
  - SMART: 50,000 - 300,000 commits (5x sampling)
  - ARCHITECTURE: > 300,000 commits (merges only)

### 3. Commit Classification
- **Heuristic-based Classification**: Categorizes commits into types (FEATURE, BUGFIX, REFACTOR, DOCS, TEST, CHORE, UNKNOWN)
- **Conventional Commit Support**: Recognizes standard conventional commit format
- **Keyword Fallback**: Secondary keyword matching for non-conventional messages

### 4. GitHub Enrichment
- **PR/Issue Fetching**: Retrieves pull requests and issues via GitHub API with reactive WebClient
- **Commit-PR Linking**: Links commits to PRs using multiple strategies:
  - Merge commit detection (`Merge pull request #123`)
  - Squash merge footer detection (`feat: add X (#1234)`)
  - Local JGit pointer lookup via `refs/pull/` refs
- **Commit-Issue Linking**: Links commits to issues by parsing closing keywords (closes, fixes, resolves, etc.)
- **Delta Enrichment**: Incremental PR/issue updates since last sync
- **Rate Limit Handling**: Automatic retry with exponential backoff for GitHub API limits

### 5. AST Parsing
- **Multi-language Support**: Java, Python, JavaScript, TypeScript, Go, C/C++, C#, Ruby, PHP
- **Function Extraction**: Parses source files and extracts function/method definitions with line numbers
- **HEAD-First Parsing**: Parses current HEAD commit for active code structure
- **Native Crash Protection**: Timeouts and null-tree guards to prevent JVM crashes

### 6. Context Builder (AI Integration)
- **Parallel Search**: Three concurrent search strategies:
  - FTS (Full-Text Search) via PostgreSQL tsvector
  - Path-based search for file path queries
  - JGit Pickaxe search for code content queries
- **Mathematical Scoring**: Combines lexical score, impact (churn), traceability boost, and recency multiplier
- **Early Exit Optimization**: Cancels expensive Pickaxe search if FTS/Path results are sufficient
- **JIT Diff Generation**: On-demand diff generation for commit context
- **Function Snippet Extraction**: Real-time function code extraction using TreeSitter

### 7. Analytics Endpoints
- **Commit Timeline**: Monthly commit activity aggregation
- **Contributor Analysis**: Top contributors by commit count
- **Hotspot Detection**: Most frequently changed files
- **Health Metrics**: Disk usage, commit/file counts, complexity scores

---

## Architecture & Modules

```
src/main/java/com/codearcheology/
├── CodeArcheologyApplication.java    # Main entry point (Spring Boot)
├── config/
│   ├── AsyncConfig.java              # Thread pool configuration (task, diff, linking executors)
│   ├── StorageConfig.java            # Repository storage path configuration
│   ├── WebClientConfig.java          # GitHub WebClient bean
│   └── RedisConfig.java              # Redis cache configuration
├── shared/
│   ├── dto/                        # Shared DTOs (RepositoryDTO, CommitDiffDTO, etc.)
│   ├── exception/                  # GlobalExceptionHandler
│   └── util/                       # StringUtil, DateTimeUtil helpers
├── repository/
│   ├── controller/
│   │   ├── RepositoryController.java # Repository CRUD and analytics endpoints
│   │   └── CommitController.java     # Commit listing endpoint
│   ├── service/
│   │   ├── RepositoryService.java    # Main orchestration for analysis/refresh
│   │   ├── GitIngestionService.java  # JGit cloning and diff processing
│   │   ├── CommitBatchService.java   # Batch commit persistence
│   │   ├── FileChangeBatchService.java # Batch file change persistence
│   │   ├── CommitService.java        # Commit query operations
│   │   ├── TreeSitterParserService.java # AST parsing orchestration
│   │   └── OnDemandDiffService.java  # JIT diff generation for context
│   ├── repository/                 # Spring Data JPA repositories
│   └── entity/                     # JPA entities (Repository, Commit, FileEntity, CommitFileChange)
├── analysis/
│   ├── controller/
│   │   └── AnalysisController.java   # Enriched data endpoints
│   ├── service/
│   │   ├── GitHubApiClient.java      # Reactive GitHub API client
│   │   ├── EnrichmentService.java    # PR/Issue ingestion pipeline
│   │   ├── CommitClassificationService.java # Commit message classification
│   │   └── CommitLinkingService.java # Commit-PR/Issue linking logic
│   ├── ast/
│   │   ├── UniversalAstParser.java   # TreeSitter multi-language parser
│   │   └── ParsedFunction.java       # Parsed function representation
│   ├── repository/                   # PR/Issue repositories
│   ├── entity/                       # PullRequest, Issue entities
│   └── enums/                        # CommitType, EnrichmentStatus
└── context/
    ├── controller/
    │   └── ContextController.java    # /api/context/{id}/build endpoint
    └── service/
        ├── ContextBuilderService.java  # Parallel context search orchestration
        ├── ContextScoringService.java  # Scoring algorithm
        ├── CommitFtsSearchService.java # PostgreSQL FTS search
        ├── CommitPathSearchService.java  # File path search
        ├── JGitPickaxeService.java     # JGit commit content search
        └── JitFetcherService.java      # JIT file content fetching
```

---

## Data/State Management

### Database Schema (PostgreSQL + Flyway Migrations)

**Core Tables:**
- `repositories`: Master repository records with status, URLs, timestamps, enrichment metadata
- `commits`: Individual commits with classification, author/committer info, churn metrics
- `files`: Source files tracked per repository
- `commit_file_changes`: Diff entries linking commits to files with line counts
- `function_entities`: Extracted functions with signature, name, language, line numbers
- `commit_function_changes`: Function-level change tracking (ADDED, MODIFIED, DELETED)
- `pull_requests`: GitHub PR data (number, title, body, state, merged date)
- `issues`: GitHub issue data
- `commit_pull_requests`: Many-to-many link between commits and PRs
- `commit_issues`: Many-to-many link between commits and issues

### Key Indexes
- Commit search vector for FTS on `commit_message`
- Repository-scoped indexes for fast filtering
- Unique constraints on commit hashes per repository

### Migration Files (V1-V12)
- V1: Core tables (repositories, commits, files, commit_file_changes)
- V3: Commit-PR/Issue linking tables
- V5: Enrichment tracking columns
- V7: Function tracking tables
- V9: Commit line counts columns
- V12: Sequence fixes for Hibernate batching

### Persistence Features
- **Flyway**: Database migrations enabled with baseline version 0
- **Hibernate**: Batch inserts (size 500), deferred constraint ordering
- **Redis**: Caching layer for commit classifications

### Storage Strategy
- **Disk**: Bare Git clones stored under `~/.code-archaeology/repos-storage/{hash}`
- **Path Hashing**: URL-based deterministic path generation for idempotency
- **Soft Archive**: JGit GC compression after ingestion to optimize storage

---

## Configuration

### Key Properties (`application.yml`)
- Database: PostgreSQL with HikariCP (pool: 5-25 connections)
- Server: Port 8080, context-path `/`
- Storage: `~/.code-archaeology/repos-storage` (configurable)
- Thread Pools:
  - Task executor: 4-8 threads
  - Diff executor: 6 threads
  - Linking executor: 4 threads
- Cache: Redis with 1-hour TTL

### Dependencies
- Spring Boot 3.2.0, Java 17
- Spring Data JPA, Flyway
- JGit 6.9.0 for Git operations
- TreeSitter bindings for 10 languages
- Redis for caching
- WebClient for reactive GitHub API calls