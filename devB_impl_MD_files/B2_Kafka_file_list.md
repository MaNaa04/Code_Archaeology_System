# Kafka Pipeline — Full File List & Descriptions

## Scope
This document covers the complete set of files required to implement the
Kafka Query Processing Pipeline (Plan Step 3 / B2.2) for the Code Archaeology System.

---

## Modifications to Existing Files (2)

### MODIFY — pom.xml
**Path:** `pom.xml`

Add the `spring-kafka` Maven dependency.
Nothing Kafka-related will compile without this on the classpath.

```xml
<dependency>
    <groupId>org.springframework.kafka</groupId>
    <artifactId>spring-kafka</artifactId>
</dependency>
```

---

### MODIFY — application.yml
**Path:** `src/main/resources/application.yml`

Add the `spring.kafka` configuration block containing:
- `bootstrap-servers` — address of the Kafka broker (default: `localhost:9092`)
- `consumer.group-id` — consumer group name so Kafka tracks which messages have been processed
- `consumer.auto-offset-reset` — `earliest` so the consumer picks up messages from the start on first run
- `consumer.key-deserializer` / `value-deserializer` — Jackson JSON deserializer for `QueryRequest`
- `producer.key-serializer` / `value-serializer` — Jackson JSON serializer for publishing messages
- Topic names as custom properties: `kafka.topic.query-requests` and `kafka.topic.query-responses`

---

## New Files (7)

---

### NEW — KafkaConfig.java
**Path:** `src/main/java/com/codearcheology/config/KafkaConfig.java`
**Package:** `com.codearcheology.config`

Creates the two Kafka topic beans and configures serialization.

Responsibilities:
- Declares `NewTopic` bean for `query.requests` (partitions: 3, replication: 1)
- Declares `NewTopic` bean for `query.responses` (partitions: 3, replication: 1)
- Configures `ProducerFactory` with `StringSerializer` for keys and `JsonSerializer` for values
- Configures `ConsumerFactory` with `StringDeserializer` for keys and `JsonDeserializer` for values
- Sets trusted packages so Jackson can deserialize `QueryRequest` and `QueryResponse`

---

### NEW — QueryResponse.java
**Path:** `src/main/java/com/codearcheology/query/dto/QueryResponse.java`
**Package:** `com.codearcheology.query.dto`

Kafka message contract for the **response** side of the pipeline.
Mirrors `QueryRequest` on the output — carries the AI answer back to the caller.

Fields:
- `String sessionId` — ties the response back to the correct user session
- `String response` — the AI-generated natural language answer from Groq
- `String status` — `SUCCESS` or `ERROR`
- `String errorMessage` — populated only when status is `ERROR`
- `long timestamp` — epoch millis when the response was produced

Annotations: `@Data @Builder @NoArgsConstructor @AllArgsConstructor`
Must be Jackson-serializable with no special ObjectMapper configuration.

---

### NEW — QueryProducer.java
**Path:** `src/main/java/com/codearcheology/query/kafka/QueryProducer.java`
**Package:** `com.codearcheology.query.kafka`

Publishes a `QueryRequest` to the `query.requests` Kafka topic.

Responsibilities:
- Injects `KafkaTemplate<String, QueryRequest>`
- Exposes `publish(QueryRequest request)` method
- Uses `request.getRepositoryId().toString()` as the message key (ensures all requests for the same repo go to the same partition)
- Logs the send at INFO level
- Called by: SSE Controller (B2.3 — not built yet), or `QueryController` for now during testing

---

### NEW — QueryConsumer.java
**Path:** `src/main/java/com/codearcheology/query/kafka/QueryConsumer.java`
**Package:** `com.codearcheology.query.kafka`

**The async AI worker.** The most important class in the Kafka pipeline.

Responsibilities:
- Annotated with `@KafkaListener(topics = "query.requests", groupId = "...")`
- Receives a `QueryRequest` message from the topic
- Calls `PromptAssemblyService.assemble(request)` — this is the bridge to B2.2
- On success: passes the answer to `ResponseProducer.publish(QueryResponse)`
- On error: publishes a `QueryResponse` with `status = ERROR` and the exception message
- Uses `.block()` here — Kafka listener methods run on a dedicated thread pool, not Netty's event loop, so blocking is safe and correct in this context
- Logs incoming request and outgoing response at INFO level

---

### NEW — ResponseProducer.java
**Path:** `src/main/java/com/codearcheology/query/kafka/ResponseProducer.java`
**Package:** `com.codearcheology.query.kafka`

Publishes a `QueryResponse` to the `query.responses` Kafka topic.

Responsibilities:
- Injects `KafkaTemplate<String, QueryResponse>`
- Exposes `publish(QueryResponse response)` method
- Uses `response.getSessionId()` as the message key
- Logs the send at INFO level
- Called by: `QueryConsumer` after it receives the Groq answer
- Kept separate from `QueryConsumer` so publishing logic is independently testable

---

### NEW — ResponseConsumer.java
**Path:** `src/main/java/com/codearcheology/query/kafka/ResponseConsumer.java`
**Package:** `com.codearcheology.query.kafka`

Listens on `query.responses` and routes completed AI answers to the correct user session.

Responsibilities:
- Annotated with `@KafkaListener(topics = "query.responses", groupId = "...")`
- Receives a `QueryResponse` message
- Looks up the correct `Sinks.Many<String>` by `sessionId` from `QuerySessionManager` (B2.3)
- Pushes the response text into the sink so the SSE stream delivers it to the frontend
- **For now (before B2.3 SSE is built):** simply logs the response — the SSE wiring is added in the next step without modifying this class
- Designed so that adding SSE routing is a one-line change, not a rewrite

---

## File Map Summary

```
MODIFY  pom.xml
MODIFY  src/main/resources/application.yml

NEW     src/main/java/com/codearcheology/config/KafkaConfig.java
NEW     src/main/java/com/codearcheology/query/dto/QueryResponse.java
NEW     src/main/java/com/codearcheology/query/kafka/QueryProducer.java
NEW     src/main/java/com/codearcheology/query/kafka/QueryConsumer.java
NEW     src/main/java/com/codearcheology/query/kafka/ResponseProducer.java
NEW     src/main/java/com/codearcheology/query/kafka/ResponseConsumer.java
```

**Total:** 2 modifications + 6 new files = 8 file operations

---

## Data Flow After This Step

```
[QueryController or SSE Controller]
         |
         | QueryProducer.publish(QueryRequest)
         ▼
   query.requests  (Kafka topic)
         |
         | @KafkaListener
         ▼
   QueryConsumer.consume(QueryRequest)
         |
         | PromptAssemblyService.assemble().block()
         ▼
      Groq API  →  AI answer (String)
         |
         | ResponseProducer.publish(QueryResponse)
         ▼
   query.responses  (Kafka topic)
         |
         | @KafkaListener
         ▼
   ResponseConsumer.consume(QueryResponse)
         |
         | → Log response now
         | → Route to SSE session (B2.3, next step)
```
