# B2.4 — SSE Controller & Streaming Pipeline
### Implementation Prompt · Code Archaeology System

---

## 🧭 Context

Spring Boot 3.2.0 · Java 17 · Base package `com.codearcheology`

**B2.1** (Groq API), **B2.2** (PromptAssemblyService), and **B2.3** (Kafka Pipeline) are
fully implemented. You are now implementing **B2.4 — the SSE Controller & Streaming layer**,
which is the client-facing entry point that ties the entire async pipeline together.

---

## 📦 Prior Module Contracts

### Already implemented — do not modify
| Class | Package | Relevant API |
|---|---|---|
| `QueryRequest` | `com.codearcheology.query.dto` | Has `sessionId: String`, `repositoryId: Long`, `question: String` |
| `QueryResponse` | `com.codearcheology.query.dto` | Has `sessionId`, `response`, `status`, `errorMessage`, `timestamp` |
| `QueryProducer` | `com.codearcheology.query.kafka` | `publish(QueryRequest request): void` |
| `ResponseConsumer` | `com.codearcheology.query.kafka` | Currently logs only — **modified in this step** to push into `QuerySessionManager` |
| `RedisTemplate<String, Object>` | `com.codearcheology.config.RedisConfig` | Already wired: `StringRedisSerializer` for keys, `GenericJackson2JsonRedisSerializer` for values |
| `StringUtil` | existing util package | Has `isEmpty` / `sanitize` only — **no hash utility** |

---

## 📁 File Operations (5 total)

```
NEW     src/main/java/com/codearcheology/query/manager/QuerySessionManager.java
NEW     src/main/java/com/codearcheology/query/controller/ChatController.java
MODIFY  src/main/java/com/codearcheology/query/kafka/ResponseConsumer.java
NEW     src/main/java/com/codearcheology/query/util/HashUtil.java
MODIFY  src/main/java/com/codearcheology/query/dto/QueryRequest.java   ← verify sessionId present
```

---

## 🔄 Full Request Flow

```
POST /api/chat/stream
        │
        ▼
ChatController.stream(request)
        │
        ├─ 1. Generate sessionId = UUID.randomUUID().toString()
        ├─ 2. Create Sinks.Many<String>, register in QuerySessionManager
        │
        ├─ 3. Emit SSE: "Received query"
        ├─ 4. Emit SSE: "Checking cache..."
        │
        ├─ 5. Check Redis → query:{sha256(repoId+question)}
        │       │
        │       ├─ CACHE HIT  → emit cached response as SSE → complete sink → return Flux
        │       │               (Kafka pipeline never touched)
        │       │
        │       └─ CACHE MISS → emit SSE: "Processing..."
        │                    → QueryProducer.publish(QueryRequest)
        │                    → return Flux (stays open, awaiting ResponseConsumer)
        │
        ▼
ResponseConsumer.consume(QueryResponse)           ← MODIFIED in this step
        │
        ├─ Look up Sinks.Many by sessionId in QuerySessionManager
        ├─ Push final AI answer into sink
        ├─ Write to Redis: query:{hash} with 30-day TTL
        └─ Complete sink → remove from QuerySessionManager map
```

---

## 1 · NEW `HashUtil.java`

**Package:** `com.codearcheology.query.util`  
**Annotations:** none (pure static utility)

### Responsibilities
- Provide one static method: `public static String sha256(String input)`
- Use `MessageDigest.getInstance("SHA-256")` directly
- Return hex-encoded digest string (lowercase)
- Wrap `NoSuchAlgorithmException` in `RuntimeException` — SHA-256 is guaranteed by the JVM spec

### Implementation
```java
public class HashUtil {

    private HashUtil() {}

    public static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }
}
```

### Redis key builders (define as constants or inline in ChatController)
```java
// Query cache key
String queryKey = "query:" + HashUtil.sha256(request.getRepositoryId() + request.getQuestion());

// Hotspot cache key (for future use — define constant now)
String hotspotKey = "hotspots:" + request.getRepositoryId();
```

---

## 2 · NEW `QuerySessionManager.java`

**Package:** `com.codearcheology.query.manager`  
**Annotations:** `@Component @Slf4j`

### Responsibilities
- Maintain `ConcurrentHashMap<String, Sinks.Many<String>>` as the sink registry
- Expose three methods:

```java
// Called by ChatController on request arrival
public Sinks.Many<String> createSession(String sessionId) {
    Sinks.Many<String> sink = Sinks.many().unicast().onBackpressureBuffer();
    sessions.put(sessionId, sink);
    log.info("Session created: {}", sessionId);
    return sink;
}

// Called by ResponseConsumer to push the final answer
public void pushToSession(String sessionId, String message) {
    Sinks.Many<String> sink = sessions.get(sessionId);
    if (sink != null) {
        sink.tryEmitNext(message);
    } else {
        log.warn("No session found for sessionId={}", sessionId);
    }
}

// Called by ResponseConsumer after pushing the final answer
public void completeSession(String sessionId) {
    Sinks.Many<String> sink = sessions.remove(sessionId);
    if (sink != null) {
        sink.tryEmitComplete();
        log.info("Session completed and removed: {}", sessionId);
    }
}
```

### Notes
- `Sinks.many().unicast().onBackpressureBuffer()` — one subscriber (the SSE connection), buffered
- `ConcurrentHashMap` — thread-safe; `QueryConsumer` and `ResponseConsumer` run on Kafka threads, not the WebFlux event loop
- No TTL/timeout logic in this step — cleanup is purely completion-driven

---

## 3 · NEW `ChatController.java`

**Package:** `com.codearcheology.query.controller`  
**Annotations:** `@RestController @RequestMapping("/api/chat") @Slf4j`

### Endpoint
```java
@PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public Flux<ServerSentEvent<String>> stream(@RequestBody QueryRequest request)
```

### Injected dependencies
```java
private final QuerySessionManager sessionManager;
private final QueryProducer queryProducer;
private final RedisTemplate<String, Object> redisTemplate;
```

### Full method logic — implement in this exact order

```java
public Flux<ServerSentEvent<String>> stream(@RequestBody QueryRequest request) {

    // 1. Generate and assign sessionId
    String sessionId = UUID.randomUUID().toString();
    request.setSessionId(sessionId);

    // 2. Register sink
    Sinks.Many<String> sink = sessionManager.createSession(sessionId);

    // 3. Build Redis cache key
    String cacheKey = "query:" + HashUtil.sha256(
        request.getRepositoryId() + request.getQuestion()
    );

    // 4. Emit initial status events
    sink.tryEmitNext("Received query");
    sink.tryEmitNext("Checking cache...");

    // 5. Check Redis cache
    Object cached = redisTemplate.opsForValue().get(cacheKey);
    if (cached != null) {
        log.info("Cache hit for sessionId={}", sessionId);
        sink.tryEmitNext((String) cached);   // emit cached AI answer
        sink.tryEmitComplete();
        sessionManager.completeSession(sessionId);
    } else {
        // 6. Cache miss — publish to Kafka
        sink.tryEmitNext("Processing...");
        queryProducer.publish(request);
        log.info("Query published to Kafka for sessionId={}", sessionId);
        // Sink stays open — ResponseConsumer will complete it
    }

    // 7. Wrap sink as SSE Flux
    return sink.asFlux()
        .map(data -> ServerSentEvent.<String>builder()
            .data(data)
            .build());
}
```

### Key constraints
- `produces = MediaType.TEXT_EVENT_STREAM_VALUE` — required for SSE
- `@RequestBody` — client POSTs JSON `{ "repositoryId": 1, "question": "..." }`
- Do **not** set `sessionId` in the request body from the client — always generated server-side
- Redis `get()` is blocking — acceptable here since it runs before Kafka publish and is a single fast lookup; do not wrap in `Mono.fromCallable` for now

---

## 4 · MODIFY `ResponseConsumer.java`

**Package:** `com.codearcheology.query.kafka`

### Current state (B2.3)
```java
@KafkaListener(topics = "${kafka.topic.query-responses}", groupId = "${spring.kafka.consumer.group-id}")
public void consume(QueryResponse response) {
    log.info("Received QueryResponse for sessionId={}, status={}", response.getSessionId(), response.getStatus());
    // TODO B2.4: route to QuerySessionManager sink by sessionId
}
```

### Modified state (B2.4) — add these two injections and replace the method body

**New injections:**
```java
private final QuerySessionManager sessionManager;
private final RedisTemplate<String, Object> redisTemplate;
```

**New method body:**
```java
@KafkaListener(topics = "${kafka.topic.query-responses}", groupId = "${spring.kafka.consumer.group-id}")
public void consume(QueryResponse response) {
    log.info("Received QueryResponse for sessionId={}, status={}", 
             response.getSessionId(), response.getStatus());

    if ("SUCCESS".equals(response.getStatus())) {
        // Push final answer into SSE sink
        sessionManager.pushToSession(response.getSessionId(), response.getResponse());

        // Write to Redis query cache (30-day TTL)
        String cacheKey = "query:" + HashUtil.sha256(
            // NOTE: we store by sessionId → cacheKey mapping is not available here.
            // See architectural note below.
        );

        // Complete the session
        sessionManager.completeSession(response.getSessionId());

    } else {
        // ERROR — push error message and complete
        String errorMsg = response.getErrorMessage() != null
            ? response.getErrorMessage()
            : "An error occurred processing your query.";
        sessionManager.pushToSession(response.getSessionId(), errorMsg);
        sessionManager.completeSession(response.getSessionId());
    }
}
```

### ⚠️ Architectural note — Redis write in ResponseConsumer

`ResponseConsumer` receives a `QueryResponse` which contains `sessionId` and `response` (the AI answer), but **not** `repositoryId` or `question` — so it cannot independently reconstruct the cache key `query:{sha256(repoId+question)}`.

**Resolution — choose one:**

**Option A (recommended):** Add `cacheKey` as a field to `QueryResponse` — the SSE Controller computes it before publishing to Kafka and includes it in the request; `QueryConsumer` copies it into `QueryResponse`; `ResponseConsumer` uses it directly.

**Option B:** Add `repositoryId` and `question` fields to `QueryResponse` so `ResponseConsumer` can recompute the key.

**Option C:** Move Redis write to `QueryConsumer` instead of `ResponseConsumer` — `QueryConsumer` has the full `QueryRequest` and the answer string available at the same moment.

> **Ask the user which option to use before implementing the Redis write in ResponseConsumer.**
> Option A (add `cacheKey: String` to `QueryResponse`) is the cleanest — one field, no redundant data.

---

## 5 · VERIFY `QueryRequest.java`

Confirm `sessionId: String` field exists from B2.3. If not present, add it:
```java
private String sessionId; // UUID string, set by ChatController at request time
```

---

## 🔑 Redis Key Reference

| Cache | Key Pattern | Value | TTL |
|---|---|---|---|
| Query cache | `query:{sha256(repoId + question)}` | AI answer `String` | 30 days |
| Hotspot cache | `hotspots:{repoId}` | Hotspot metadata | 6 hours |

> **First Redis usage in the project** — `RedisTemplate<String, Object>` bean already wired
> in `RedisConfig.java`. No additional config needed.

---

## ✅ Constraints & Style Rules

| Rule | Detail |
|---|---|
| Logging | `@Slf4j` throughout |
| Config injection | `@Value` only |
| SSE content type | `MediaType.TEXT_EVENT_STREAM_VALUE` on `@PostMapping` |
| sessionId source | Always server-generated in `ChatController` — never client-supplied |
| Sink type | `Sinks.many().unicast().onBackpressureBuffer()` — one SSE subscriber per session |
| Thread safety | `ConcurrentHashMap` in `QuerySessionManager` — Kafka threads write, WebFlux thread reads |
| Redis client | `RedisTemplate<String, Object>` — blocking calls acceptable in controller (pre-Kafka) |
| Cache hit path | Kafka **never** touched on cache hit — sink completes immediately |
| SHA-256 input | `repositoryId.toString() + question` concatenated (no separator) |
| `ResponseConsumer` | Only two injections added + method body replaced — listener annotation unchanged |

---

## 📋 Execution Order

Implement and confirm each file before proceeding:

1. `HashUtil.java` — SHA-256 utility (depended on by controller and consumer)
2. `QuerySessionManager.java` — sink registry
3. `ChatController.java` — SSE endpoint, cache check, Kafka publish
4. **Resolve Redis-write-in-ResponseConsumer architectural question** (Option A/B/C above)
5. `ResponseConsumer.java` — add injections, replace method body, add Redis write
6. `QueryRequest.java` — verify `sessionId` field present

---

## ⚡ Open Decision Before Implementation

> **Before writing `ResponseConsumer`**, confirm how the Redis cache key reaches it:
>
> - **Option A** ← recommended: add `String cacheKey` field to `QueryResponse`
> - **Option B**: add `repositoryId` + `question` fields to `QueryResponse`
> - **Option C**: move Redis write into `QueryConsumer` (has full context already)
