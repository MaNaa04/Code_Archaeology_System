# B2.1 Groq API Integration — Honest Plan Review

## Verdict Summary

The plan is **architecturally sound at the concept level** but has **several real problems** when held against the actual codebase. Some of what devB wrote as "decisions" are already decided by existing code they apparently did not read carefully. Other parts have genuine design errors that will cause pain during B2.3 and B2.5 integration.

---

## ✅ What Is Correct

### 1. WebClient over RestTemplate — Correct
`spring-boot-starter-webflux` is confirmed in `pom.xml`. The reasoning is valid.

### 2. Externalize model config to `application.yml` — Correct
The existing pattern for GitHub confirms this (`${GITHUB_API_URL:https://api.github.com}`). Model in yml is the right call.

### 3. Separate `GroqApiClient` service — Correct
The codebase already has `GitHubApiClient` as a dedicated HTTP service class following the exact same pattern. devB is mirroring established architecture here. Good.

### 4. DTOs as typed POJOs — Correct
The codebase uses typed DTOs everywhere (see `context/dto/`, `repository/dto/`). Untyped `Map<String, Object>` would be out of pattern.

### 5. `GroqApiException` as a custom exception — Correct
The project already has a `GlobalExceptionHandler` and `ResourceNotFoundException` in `shared/exception/`. Following this pattern is right.

---

## ❌ Problems — Some Real, Some Serious

---

### Problem 1: The `GroqConfig` class is almost certainly redundant [REAL ISSUE]

The plan says:
> "You should check whether a generic WebClient bean already exists there."

devB wrote this as a future check. **It's not a future check — it's already decided.** `WebClientConfig.java` exists and produces a `githubWebClient` bean. The plan is telling devB to do something they should have already done before writing the plan.

**What the plan SHOULD say**: Because `WebClientConfig` already exists and follows a specific pattern (Netty connection pool, custom codec, headers), `GroqConfig` must:
1. **Not** be called `GroqConfig` — the existing pattern names it by domain: `WebClientConfig`. A second config class for Groq is fine but the plan doesn't acknowledge the structural tension.
2. **Must** use `@Bean("groqWebClient")` and the injecting `GroqApiClient` must use `@Qualifier("groqWebClient")` — the plan says "should" when this is **mandatory**, not optional. Without it, Spring will throw `NoUniqueBeanDefinitionException` at startup because two `WebClient` beans exist.

This is not a recommendation. **This is a compile-time boot failure if skipped.**

---

### Problem 2: The method signature recommendation contradicts itself [DESIGN ERROR]

The plan says two things:
> "Design the method signature to return `Mono<String>` from the start so refactoring to reactive later is a one-line change"

Then also says:
> "using `.block()` (synchronous) is fine for verification"

These two statements are in direct contradiction. If you return `Mono<String>`, the caller does `.block()` — which means the test is actually reactive at the declaration level, and the only synchronous part is the subscriber. That's fine. **But the problem is the plan never tells devB WHERE `.block()` lives.**

If `GroqApiClient.sendPrompt()` returns `Mono<String>` and the Kafka consumer (B2.3) also calls `.block()` on it — you've defeated the entire reactive pipeline inside a Kafka thread. This is a thread-starvation risk. The plan needed to explicitly say: **`.block()` only in the test/standalone verification. In B2.3, chain reactively — never block inside a Kafka listener.**

The plan does not say this clearly. It's vague enough that devB could implement `.block()` inside the production Kafka listener and call it "fine for now."

---

### Problem 3: Package placement breaks the existing module convention [STRUCTURAL ISSUE]

The plan proposes:
```
com.codearcheology.groq/
├── config/
├── client/
└── dto/
```

Look at the actual package structure:
```
com.codearcheology.analysis/     (has controller, dto, entity, enums, repository, service)
com.codearcheology.context/      (has controller, dto, service)
com.codearcheology.repository/   (has controller, dto, entity, ingestion, repository, service)
com.codearcheology.shared/       (has dto, exception, util)
com.codearcheology.config/       (flat — all config beans live here)
```

The pattern is **feature modules**, not **technology modules**. Every module contains its own `dto/`, `service/`, `controller/` subdirectories.

A `com.codearcheology.groq/` package with sub-packages `config/`, `client/`, `dto/` is a **technology-first** layout. It puts config inside a feature package, which conflicts directly with how the project is structured — all config beans live in the flat `com.codearcheology.config/` package.

**What should actually happen:**
- `GroqConfig` → `com.codearcheology.config.GroqConfig` (consistent with `WebClientConfig`, `RedisConfig`, `AsyncConfig`)
- `GroqApiClient` → either `com.codearcheology.context.service.GroqApiClient` (it serves the query/context feature) OR a new `com.codearcheology.query/service/` if a full query module is being introduced
- DTOs → `com.codearcheology.context.dto.groq/` or `com.codearcheology.query.dto/`

The proposed `com.codearcheology.groq.config` is a structural anomaly that devB needs to fix before writing a line of code.

---

### Problem 4: `PromptAssemblyService` is mentioned but not designed [PLANNING GAP]

The plan's flow diagram shows:
```
ContextBuilderService (devA) → result
     + CommitService.getHotspots()
     → PromptAssemblyService (new, wraps both)
     → GroqApiClient
```

But B2.1 doesn't define `PromptAssemblyService` at all. This is B2.1's output feeding B2.2's missing piece. The plan calls it out but then defers it to some unnamed later step. This is a gap — devB should at least define the interface/signature of `PromptAssemblyService` in B2.1 even if the implementation is B2.2, so that `GroqApiClient`'s public API is designed to be called correctly from day one.

Without this, devB will likely design `GroqApiClient.sendPrompt(String rawPrompt)` and then realize in B2.2 that the method signature is wrong because the prompt needs structured context (repoId, query, ContextResult) rather than a pre-assembled string.

---

### Problem 5: Timeout configuration omitted [MISSING]

`WebClientConfig.java` sets:
```java
.responseTimeout(Duration.ofSeconds(15))
new ReadTimeoutHandler(15)
new WriteTimeoutHandler(15)
```

The Groq API is an LLM inference endpoint. A 15-second timeout is likely **too short** for a large model response with `max_tokens` set to anything meaningful (llama3-70b can take 20–45 seconds for a substantive answer). The plan says nothing about timeout configuration for the Groq WebClient.

This will surface as mysterious `ReadTimeoutException` in testing, not as a Groq API error, and will be hard to debug.

---

### Problem 6: No mention of `@ConfigurationProperties` binding vs `@Value` [MINOR BUT REAL]

The plan says:
> "Reads groq.api.url, groq.api.key, and groq.api.model from application.yml (via @ConfigurationProperties or @Value)"

The existing codebase is entirely `@Value`-based. `@ConfigurationProperties` is a different mechanism with different failure modes (needs `@EnableConfigurationProperties`, needs a default constructor or `@ConstructorBinding`, can fail silently in some Spring Boot versions if misconfigured).

The plan presents them as equivalent options. They are not equivalent. Picking `@ConfigurationProperties` without understanding the setup will waste time. Since the rest of the codebase uses `@Value`, use `@Value`. This "or" in the plan is a false equivalence that could send devB down the wrong path.

---

## Summary Table

| Area | Status | Severity |
|---|---|---|
| `@Qualifier` on groqWebClient | **Mandatory, not optional** | 🔴 Boot failure if skipped |
| Package placement | **Wrong structure** | 🔴 Architectural inconsistency |
| `.block()` placement guidance | **Ambiguous** | 🟠 Thread-starvation risk in B2.3 |
| `PromptAssemblyService` interface | **Undefined** | 🟠 Will cause B2.2 rework |
| Timeout config for Groq | **Missing** | 🟡 Will cause confusing test failures |
| `@ConfigurationProperties` vs `@Value` | **False equivalence** | 🟡 Wasted time risk |
| WebClient rationale | ✅ Correct | — |
| DTOs as POJOs | ✅ Correct | — |
| Model externalization | ✅ Correct | — |
| Dedicated client service | ✅ Correct | — |

---

## What DevB Must Fix Before Writing Code

1. **Confirm `@Qualifier`** — non-negotiable, document it as mandatory in the impl.
2. **Fix package layout** — `GroqConfig` goes in `com.codearcheology.config`, not inside a groq feature package.
3. **Define `PromptAssemblyService` interface** — at minimum the method signature, even as a stub.
4. **Specify Groq-specific timeout** — minimum 30s response timeout, consider 60s for large responses.
5. **Commit to `@Value`** — remove the `@ConfigurationProperties` option to avoid confusion.
6. **Clarify `.block()` scope** — explicitly document that `.block()` is test-only, never inside Kafka consumer thread.
