# Code Archaeology System — Cloud Deployment Readiness Guide

## What is this document?
This document lists all the things that currently work fine on a local development machine
but **will break** when the Code Archaeology System is deployed to a cloud environment
(such as Supabase, AWS, GCP, Render, Railway, or Heroku).

Each issue is explained in simple terms, followed by the root cause and the recommended solution.

---

## About the Application (Context for AI/Readers)

The **Code Archaeology System** is a Spring Boot (Java 17) application that:
1. Accepts a GitHub repository URL via a REST API.
2. Clones the repository to local disk using JGit (a Java Git library) or the native `git` binary.
3. Walks through all commits, extracts file diffs, and stores them in a PostgreSQL database.
4. Parses the source code using Tree-sitter (a native code parser with JNI bindings).
5. Fetches Pull Requests and Issues from the GitHub API and enriches the database.
6. Uses Apache Kafka as a message queue to handle async query processing.
7. Uses Redis for caching.
8. Exposes a query API backed by Groq (an LLM API) to answer questions about the codebase.

**Current stack:**
- Java 17 / Spring Boot 3.2
- PostgreSQL (local Docker, port 5433)
- Redis (local Docker, port 6379)
- Apache Kafka (local Docker, port 9092)
- Tree-sitter (JNI native bindings)
- GitHub REST API + Groq API
- Local disk storage for cloned repos (`C:\Users\MANAS\.code-archaeology\repos-storage\`)

---

## Issue 1 — Ephemeral Disk Storage (CRITICAL)

### What is happening right now?
When the application clones a GitHub repository, it saves all the files to a folder on
the local computer's hard drive. For example:
```
C:\Users\MANAS\.code-archaeology\repos-storage\spring-projects-spring-petclinic-a231ae35\
```
This folder persists between application restarts on a local machine because it is
stored on a physical hard disk.

### Why will this break on the cloud?
Cloud platforms do not give your application a permanent hard drive. Instead, they provide
a **temporary (ephemeral) filesystem** that is tied to the lifetime of the running container.

Every time any of these events happen:
- A new version of the app is deployed.
- The container crashes and restarts.
- The platform auto-scales the application down to zero and back up.

**The entire `repos-storage` folder and all cloned repositories will be permanently deleted.**

The next time a user queries a repository that was previously ingested, the application
will try to open files that no longer exist and crash with errors like `NoSuchFileException`.

Additionally, cloud instances often have very limited temporary storage (typically 512MB
to a few GB), which would fill up after cloning just a few large repositories.

### Solution
You need to provide **persistent, external storage** that survives container restarts.

**Option A — Cloud Network Volume (Recommended for full functionality)**
Attach a managed network filesystem to your container so all files are stored outside
the container's temporary disk.
- **AWS:** Use EFS (Elastic File System) and mount it to your container.
- **GCP:** Use Filestore and mount it to your Cloud Run or GKE instance.
- **Azure:** Use Azure Files (SMB/NFS share).

**Option B — Re-clone on demand**
Modify the application logic to detect when a repository's local storage directory
is missing (because the container restarted) and automatically trigger a fresh clone.
This avoids the need for a persistent volume, but means the first query after a restart
will be slow because it has to re-clone the repository.

**Option C — Store processed data only (No local clone at runtime)**
Refactor the ingestion pipeline to fully process a repository (extract all commits,
diffs, and AST data) and store everything in the PostgreSQL database during ingestion.
After ingestion is complete, the cloned repository folder is no longer needed for
queries. This is the cleanest long-term architecture but requires the most code changes.

---

## Issue 2 — Apache Kafka (Localhost Broker)

### What is happening right now?
The application connects to an Apache Kafka message broker running on `localhost:9092`.
This Kafka instance is started via `docker-compose.yml` on the developer's local machine.

Kafka is used to handle asynchronous communication between different parts of the
application (e.g., sending query requests and receiving AI-generated responses).

### Why will this break on the cloud?
When the application is deployed to a cloud container, there is no `localhost:9092` Kafka
broker running alongside it. The application will fail to start with connection refused errors.

Furthermore, if you run a self-managed Kafka on the cloud (which is complex and expensive),
the application does not currently have any security configuration (no username, no
password, no SSL). Most managed Kafka cloud services require authenticated, encrypted
connections that the current code cannot handle.

### Solution

**Option A — Upstash Kafka (Easiest, Free Tier Available)**
Upstash is a serverless Kafka provider with a generous free tier. It provides a
connection URL, username, and password.

You would update `application.properties` (or environment variables) to add:
```properties
spring.kafka.bootstrap-servers=<your-upstash-bootstrap-url>
spring.kafka.properties.sasl.mechanism=SCRAM-SHA-256
spring.kafka.properties.security.protocol=SASL_SSL
spring.kafka.properties.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="<user>" password="<password>";
```

**Option B — Confluent Cloud Kafka**
Confluent is the company behind Kafka and offers a managed cloud service with a
similar SASL/SSL configuration approach.

**Option C — Replace Kafka with a Simpler Queue**
If the Kafka-specific features (like partitioned topics or exactly-once delivery) are
not strictly required, the query processing pipeline could be simplified to use:
- **AWS SQS** (Simple Queue Service) — very cheap and easy to configure.
- **RabbitMQ on CloudAMQP** — has a free tier.
- **Database-backed queue** — store pending queries directly in PostgreSQL and poll them.

---

## Issue 3 — PostgreSQL Database (Localhost Connection)

### What is happening right now?
The application connects to a PostgreSQL database running on `localhost:5433` via a
local Docker container. Connection credentials are stored in the `.env` file:
- Host: `localhost`
- Port: `5433`
- Database: `code_archaeology`
- Username: `dev`
- Password: `dev123`

### Why will this break on the cloud?
On a cloud server, `localhost` refers to the server container itself, not a database
container. There is no PostgreSQL database running on the cloud server's localhost.

Additionally, cloud-managed databases (like Supabase PostgreSQL) enforce **SSL/TLS
encrypted connections**. If the application connects without SSL, the database server
will reject the connection entirely.

### Solution

**Step 1 — Use a Cloud Database**
Create a PostgreSQL database on a managed cloud provider:
- **Supabase** — free tier, runs PostgreSQL, provides a direct connection URL.
- **Neon** — serverless PostgreSQL, free tier, great for apps that scale to zero.
- **AWS RDS** / **GCP Cloud SQL** — more expensive, better for production at scale.
- **ElephantSQL** — simple free-tier PostgreSQL hosting.

**Step 2 — Update the Connection String**
Replace the connection string in your configuration with the cloud database URL.
Make sure the JDBC URL includes SSL mode:
```properties
# Example for Supabase
spring.datasource.url=jdbc:postgresql://<supabase-host>:5432/postgres?sslmode=require
spring.datasource.username=<cloud-db-username>
spring.datasource.password=<cloud-db-password>
```

**Step 3 — Never hard-code credentials**
All connection details must come from environment variables injected by the cloud
platform at runtime, never from committed files:
```properties
spring.datasource.url=${DATABASE_URL}
spring.datasource.username=${DB_USERNAME}
spring.datasource.password=${DB_PASSWORD}
```

---

## Issue 4 — Redis (Localhost Connection)

### What is happening right now?
The application connects to a Redis caching server running on `localhost:6379` via a
local Docker container. Redis is used to cache computed results so the application
does not need to recompute them on every request.

### Why will this break on the cloud?
Same reason as PostgreSQL — `localhost:6379` does not exist on a cloud server.
The Spring Boot application will fail to connect to Redis at startup and either crash
or throw errors on any cached endpoint.

### Solution

**Option A — Upstash Redis (Easiest, Free Tier)**
Upstash provides a serverless Redis instance with a REST-compatible API. You get a
`REDIS_URL` that includes the host, port, and password.

Update configuration:
```properties
spring.data.redis.url=${REDIS_URL}
# Or individually:
spring.data.redis.host=${REDIS_HOST}
spring.data.redis.port=${REDIS_PORT}
spring.data.redis.password=${REDIS_PASSWORD}
spring.data.redis.ssl.enabled=true
```

**Option B — Redis Cloud (by Redis)**
The official Redis cloud service. Has a free tier and supports all Redis features.

**Option C — Disable Caching in production (temporary)**
If Redis is not critical at launch, caching can be temporarily disabled via:
```properties
spring.cache.type=none
```
This keeps the app running without Redis while you set up a proper cloud Redis instance.

---

## Issue 5 — Horizontal Scaling (Multiple Instances)

### What is happening right now?
The application always runs as a single instance on a single machine. The application
assumes that all data (cloned repos on disk, database) is accessible to the one process
that is running.

### Why will this break on the cloud?
Cloud platforms automatically scale applications horizontally — meaning they run
multiple copies of your application simultaneously to handle more traffic.

Imagine the following scenario:
1. **Instance A** receives an API call: `POST /analyze?url=https://github.com/...`
   Instance A clones the repository to `/storage/repo-abc123/`.
2. A user then sends a query: `GET /query?repo=repo-abc123&q=What does this class do?`
3. **Instance B** (a different container, with its own separate disk) receives this query.
4. Instance B tries to open `/storage/repo-abc123/` — but this folder only exists on
   Instance A's disk. **Instance B crashes with a file-not-found error.**

### Solution

**Short-term (Simple)**
Configure the cloud platform to run only **one instance** of the application at all times
(no horizontal scaling). This is acceptable for a solo project or low-traffic scenario.
- On Render: set `scaling.minInstances=1, maxInstances=1`.
- On AWS ECS: set `desiredCount=1`.

**Long-term (Production-Ready)**
Implement a shared storage layer so all instances can access the same repository data.
- Mount a shared **NFS volume** (AWS EFS or GCP Filestore) to all container instances.
- All instances write to and read from the same shared directory, eliminating the
  per-instance disk dependency entirely.

---

## Issue 6 — Tree-sitter (Native JNI Libraries)

### What is happening right now?
The application uses Tree-sitter, a native C library, to parse source code into
Abstract Syntax Trees (AST). In Java, native C libraries are loaded via JNI
(Java Native Interface). The `.dll` (Windows) or `.so` (Linux) binary files are
bundled inside the Tree-sitter JAR dependency.

### Why will this break on the cloud?
Cloud servers run on **Linux**, not Windows. When your Docker image builds the
application on an AMD64 (x86_64) machine, the bundled native libraries are compiled
for Linux AMD64.

The risk: if your cloud provider uses **ARM64 architecture** (e.g., AWS Graviton
instances, Apple Silicon-based nodes), the native binary compiled for AMD64 will
refuse to load on ARM64. The application will crash at startup with an
`UnsatisfiedLinkError`.

### Solution

**Step 1 — Confirm your build target architecture**
When building your Docker image, always explicitly specify the platform:
```bash
docker build --platform linux/amd64 -t code-archaeology .
```
This ensures the image and its JNI binaries are always compiled for AMD64,
regardless of what machine you are building on.

**Step 2 — Choose a cloud region/instance type that uses AMD64**
When selecting your cloud server, verify it runs on AMD64/x86_64 architecture
and not on ARM-based processors (Graviton on AWS, Tau T2D on GCP).

**Step 3 — Test at startup**
Add a startup check (or integration test) that loads the Tree-sitter parser immediately
when the application starts. If it fails, the application should exit immediately with
a clear error message, rather than failing silently on the first user request.

---

## Issue 7 — Dynamic Port Binding

### What is happening right now?
The application is hardcoded to listen on port `8080` (in `application.properties` or
by default in Spring Boot). This works fine on a local machine where you control which
port the app uses.

### Why will this break on the cloud?
Many cloud platforms (Heroku, Render, Railway, GCP Cloud Run) do NOT let you choose
which port your container listens on. The platform assigns a random port at runtime
and communicates it to your container via the **`$PORT` environment variable**.

If your app is hardcoded to port `8080` but the platform expects it to be on port
`43521` (for example), the platform's health check will fail, it will assume the app
never started, and it will terminate the container.

### Solution
Update `application.properties` to respect the `$PORT` environment variable
with a fallback to `8080` for local development:
```properties
server.port=${PORT:8080}
```
This single change makes the app compatible with every major cloud platform.

---

## Issue 8 — API Keys and Secrets in `.env` File

### What is happening right now?
Sensitive credentials (GitHub API token, Groq API key, database passwords) are stored
in a `.env` file in the project root. This file is read by the application at startup.

### Why will this break (or be dangerous) on the cloud?
1. Most cloud platforms do not support `.env` files directly. The file simply does not
   exist on the cloud server.
2. If the `.env` file is accidentally committed to a public Git repository, all API keys
   and database passwords are exposed to the internet permanently (even if deleted later,
   Git history retains it).

### Solution

**Step 1 — Ensure `.env` is in `.gitignore`**
Verify that the `.gitignore` file contains `.env` so it is never committed.

**Step 2 — Use the cloud platform's secret management**
Every cloud platform has a way to inject environment variables into your container at
runtime:
- **Render / Railway / Heroku:** Set environment variables directly in the dashboard UI.
- **AWS:** Use AWS Secrets Manager or ECS Task Definition environment variables.
- **GCP:** Use Google Secret Manager or Cloud Run environment variable configuration.

These are injected as standard environment variables (e.g., `GROQ_API_KEY`) that your
existing `${GROQ_API_KEY}` Spring Boot configuration will automatically pick up.

---

## Summary Checklist

| # | Issue | Priority | Status |
|---|-------|----------|--------|
| 1 | Ephemeral disk storage (repo clone path) | 🔴 Critical | Needs Solution |
| 2 | Kafka on localhost | 🔴 Critical | Needs Cloud Provider |
| 3 | PostgreSQL on localhost | 🔴 Critical | Needs Cloud Provider |
| 4 | Redis on localhost | 🟠 High | Needs Cloud Provider |
| 5 | Horizontal scaling / multi-instance disk conflict | 🟠 High | Needs Architecture Decision |
| 6 | Tree-sitter native JNI architecture mismatch | 🟡 Medium | Needs Build Flag |
| 7 | Hardcoded port 8080 | 🟡 Medium | One-line Fix |
| 8 | API keys in `.env` file | 🟡 Medium | Platform Secrets Config |

---

*Document generated for the Code Archaeology System — Java 17 / Spring Boot 3.2*
*Prepared for cloud deployment readiness review.*
