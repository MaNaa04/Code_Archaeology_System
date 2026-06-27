# Phase 2 (Developer B) – Final Implementation Roadmap

## Final Scope

### Implement

* B2.1 – Groq API Integration
* B2.2 – Kafka Query Processing Pipeline
* B2.3 – SSE Streaming Controller
* B2.4 – Natural Language Query Engine
* B2.7 – Redis Caching
* B2.8 – Hotspot Integration

---

# Target Architecture

## End-to-End Query Flow

```text
User Query
      ↓
SSE Controller
      ↓
Redis Cache Check
      ↓
(Cache Hit?)
      ↓
Yes → Return Cached Response

No
      ↓
Kafka query.requests
      ↓
AI Processing Worker
      ↓
Natural Language Query Engine
      ↓
ContextBuilder
      ↓
Repository Context Collection
      ↓
Groq API
      ↓
Kafka query.responses
      ↓
SSE Streaming
      ↓
Frontend
      ↓
Store Final Response In Redis
```

---

# Phase 1 – AI Foundation

## B2.1 Groq API Integration

### Configuration

Configure Groq credentials and model settings.

```yaml
groq:
  api:
    url: https://api.groq.com/openai/v1/chat/completions
    key: ${GROQ_API_KEY}
    model: llama3-70b-8192
```

### Components

#### GroqConfig

Responsible for:

* Loading API configuration
* Creating reusable WebClient bean

---

#### GroqApiClient

Responsible for:

* Sending prompts to Groq
* Receiving responses
* Supporting future streaming integration

---

#### DTOs

Create request and response DTOs:

```text
GroqRequest
GroqResponse
Message
Choice
```

---

## B2.4 Natural Language Query Engine

### Responsibilities

Convert user questions into repository evidence.

### Inputs

* User Query
* Repository Id

### Data Sources

* PostgreSQL
* Commit metadata
* Source code metadata
* Repository statistics

### Retrieval Techniques

* Keyword Matching
* PostgreSQL Full Text Search

### Output

Relevant repository evidence for the Context Builder.

---

## B2.8 Hotspot Integration

### Existing Source

Consume existing Hotspot API/Service.

### Flow

```text
Hotspot Service
      ↓
Top Hotspot Files
      ↓
Context Builder
```

### Context Usage

Inject hotspot information into AI prompts for:

* Risk analysis
* Maintainability analysis
* Performance discussions
* Code health questions

---

## Context Builder

### Purpose

Create the final prompt sent to Groq.

### Collects

#### Repository Information

* Repository name
* Description

#### Commit Context

* Recent commits
* Commit messages

#### Search Results

* Evidence from Query Engine

#### Hotspot Context

* Top hotspot files

#### User Question

* Original user query

---

### Output

Single formatted prompt:

```text
Repository Context

Recent Commits:
...

Hotspot Files:
...

Relevant Evidence:
...

User Question:
...
```

---

# Phase 2 – Kafka Infrastructure

## B2.2 Kafka Query Processing Pipeline

### Required Topics

```text
query.requests
query.responses
```

---

## Producer Flow

```text
Frontend Request
      ↓
Publish query.requests
```

---

## Consumer Flow

```text
query.requests
      ↓
AI Worker
      ↓
Context Builder
      ↓
Groq API
      ↓
Publish query.responses
```

---

## Components

### QueryProducer

Publishes incoming user requests.

---

### QueryConsumer

Consumes requests and triggers AI processing.

---

### ResponseProducer

Publishes AI-generated responses.

---

### ResponseConsumer

Streams responses back to users.

---

# Phase 3 – Streaming Layer

## B2.3 SSE Streaming Controller

### Technology

* Spring WebFlux
* Server Sent Events (SSE)

---

## Endpoint

```text
POST /api/chat/stream
```

or

```text
GET /api/chat/stream/{sessionId}
```

depending on implementation preference.

---
## Responsibilities
### Receive Query
Accept user question.
---


### Create Session

Generate unique request/session identifier.

---

### Publish Kafka Event

Send request to:

```text
query.requests
```

---

### Stream Response

Listen for:

```text
query.responses
```

and stream chunks to frontend.

---

## Response Type

```java
Flux<ServerSentEvent<String>>
```

---

## Result

Frontend receives tokens progressively:

```text
Analyzing repository...
Checking hotspots...
Found potential bottlenecks...
```

instead of waiting for the entire response.

---

# Phase 4 – Redis Caching

## B2.7 Redis Cache Layer

### Cache 1

#### Query Cache

Key:

```text
query:{sha256}
```

Stores:

```text
Final AI Response
```

TTL:

```text
30 Days
```

---

### Cache 2

#### Hotspot Cache

Key:

```text
hotspots:{repoId}
```

Stores:

```text
Hotspot Metadata
```

TTL:

```text
6 Hours
```

---

## Query Flow With Cache

```text
User Query
      ↓
Generate SHA256
      ↓
Redis Lookup
      ↓
Cache Hit?
      ↓
Yes → Return Response

No
      ↓
Kafka Processing
      ↓
Groq Response
      ↓
Store In Redis
      ↓
Return Response
```

---

# Recommended Development Order

## Step 1

Build:

* GroqConfig
* GroqApiClient
* DTOs

Goal:

Successfully send prompt and receive Groq response.

---

## Step 2

Build:

* Query Engine
* Hotspot Integration
* Context Builder

Goal:

Generate repository-aware prompts.

---

## Step 3

Build:

* Kafka Configuration
* Producers
* Consumers
* Topics

Goal:

Asynchronous AI processing.

---

## Step 4

Build:

* SSE Controller
* Streaming Response Layer

Goal:

Real-time frontend updates.

---

## Step 5

Build:

* Redis Configuration
* Query Cache
* Hotspot Cache

Goal:

Reduce latency and repeated AI calls.

---

# Deliverables

### AI Layer

* GroqConfig
* GroqApiClient
* ContextBuilder
* QueryEngine

### Messaging Layer

* Kafka Topics
* Producers
* Consumers

### Streaming Layer

* SSE Controller
* WebFlux Integration

### Caching Layer

* Redis Configuration
* Query Cache
* Hotspot Cache

### Integrations

* PostgreSQL Evidence Retrieval
* Existing Hotspot Service Integration

This roadmap represents the finalized implementation plan for Developer B Phase 2.
