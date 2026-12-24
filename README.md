# Automated Payroll Processing Engine

[![Payroll Backend CI](https://github.com/Noorujoye/Automated-Payroll-Processing-System/actions/workflows/ci.yml/badge.svg)](https://github.com/Noorujoye/Automated-Payroll-Processing-System/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0.10-brightgreen)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-blue)
![Redis](https://img.shields.io/badge/Redis-7-red)
![Docker](https://img.shields.io/badge/Docker-Ready-2496ED)

An asynchronous, fault-tolerant **backend payroll processing engine** built with **Java 21**, **Spring Boot 4**, **PostgreSQL 16**, **Redis 7**, **JWT RBAC**, **Server-Sent Events (SSE)**, **Micrometer/Prometheus**, and **Docker**.

This system accepts bulk monthly attendance and compensation CSV uploads (up to 150 MB), validates and calculates employee net payouts in background batches without blocking HTTP threads, isolates faulty rows without failing valid employees, prevents double payouts across retries and re-uploads, enforces two-person maker–checker approval, and streams large result files directly from PostgreSQL without loading tables into JVM memory.

---

## Table of Contents

1. [What Problem This Engine Solves](#what-problem-this-engine-solves)
2. [How the Engine Works (Architecture & State Flows)](#how-the-engine-works-architecture--state-flows)
3. [Problems I Solved, Research & Key Engineering Learnings](#problems-i-solved-research--key-engineering-learnings)
4. [Database Schema](#database-schema)
5. [Project Structure (`com.noorain.payroll`)](#project-structure-comnoorainpayroll)
6. [Easy Step-by-Step Setup](#easy-step-by-step-setup)
7. [API Walkthrough (`curl`) & Sample Responses](#api-walkthrough-curl--sample-responses)
8. [Endpoint & Configuration Reference](#endpoint--configuration-reference)
9. [Testing, Observability & CI Pipeline](#testing-observability--ci-pipeline)
10. [Honest Trade-Offs & Future Scaling Roadmap](#honest-trade-offs--future-scaling-roadmap)

---

## What Problem This Engine Solves

In real organizations, HR and finance teams export attendance and salary sheets (often tens or hundreds of thousands of rows) and upload them for monthly payroll runs. Building a naive synchronous REST controller for this breaks in production for five reasons:

1. **HTTP Request Timeouts:** Parsing and inserting large CSVs inside an HTTP request blocks Tomcat worker threads and hits gateway timeouts.
2. **All-or-Nothing Failures:** A single typo (e.g., negative salary or `present_days > working_days`) should not reject 9,999 valid employees; teams need valid payouts saved and bad rows isolated with clear machine-readable error codes.
3. **Duplicate Payouts:** Network retries, accidental double-clicks, or mid-crash restarts must never pay the same employee twice for the same month.
4. **Memory Crashes (OOM):** Using `findAll()`, `OFFSET` pagination, or Hibernate derived deletes (`deleteByJobId`) on huge tables pulls hundreds of thousands of entities into JVM RAM.
5. **Financial Integrity & Security Risks:** Floating-point math (`double`) drifts pennies, self-registration must never let users grant themselves `HR_ADMIN`, and an uploader should not approve their own payroll run.

**What this engine does:** It acts as a resilient ingestion, validation, calculation, audit, and streaming-export pipeline that handles all five failure modes deterministically.

---

## How the Engine Works (Architecture & State Flows)

### System Architecture

```mermaid
flowchart LR
    Client["Client (HR_ADMIN / FINANCE_VIEWER)"] -->|"1. POST /v1/payroll/upload (JWT)"| Security["JwtAuthenticationFilter + SecurityConfig"]
    Security -->|"Role Checked"| Controller["PayrollController"]
    Controller --> Service["PayrollService (Single-Pass Copy + SHA-256)"]
    Service -->|"Temp Staging -> Atomic Rename"| Disk["Upload Storage"]
    Service -->|"2. Save QUEUED Job"| PG[("PostgreSQL 16")]
    Service -->|"3. Async Dispatch (AbortPolicy -> 503 if full)"| WorkerPool["payrollTaskExecutor (Core 2, Max 4, Queue 50)"]
    WorkerPool --> Worker["PayrollWorkerService (Single-Pass CSV + 250-Row Batches)"]
    Worker -->|"Batch JDBC Inserts (SEQUENCE, alloc=250)"| PG
    Worker -->|"PayrollProgressEvent"| SSE["PayrollSseService (15s Keepalive)"]
    Worker -->|"PayrollJobCompletedEvent"| NotifyPool["notificationTaskExecutor (Bulkhead)"]
    NotifyPool --> NotifySvc["PayrollNotificationService"]
    NotifySvc --> PG
    SSE -->|"Live Progress (SSE)"| Client
    Client -->|"GET /summary"| Cache["PayrollCacheService (Cache-Aside)"]
    Cache <-->|"1h TTL / Evict on Retry & Void"| Redis[("Redis 7")]
    Cache -.->|"Graceful Fallback if Redis Down"| PG
    Client -->|"GET /download (StreamingResponseBody)"| Stream["Keyset Cursor CSV Export (id > lastId)"]
    Stream --> PG
```

### Job Execution & Approval Lifecycle

```mermaid
stateDiagram-v2
    [*] --> QUEUED: Upload accepted (202)
    QUEUED --> PROCESSING: Worker picks up job
    PROCESSING --> COMPLETED: All rows valid
    PROCESSING --> PARTIAL: Valid + invalid rows isolated
    PROCESSING --> FAILED: 0 valid rows / fatal error / crash recovery
    FAILED --> QUEUED: HR_ADMIN retry (afterCommit)
    PARTIAL --> QUEUED: HR_ADMIN retry (skips already saved rows)

    COMPLETED --> APPROVED: Second HR_ADMIN approves (Maker-Checker)
    PARTIAL --> APPROVED: Second HR_ADMIN approves (Maker-Checker)
    COMPLETED --> VOIDED: HR_ADMIN voids (bulk JPQL delete)
    PARTIAL --> VOIDED: HR_ADMIN voids (bulk JPQL delete)
    FAILED --> VOIDED: HR_ADMIN voids
```

---

## Problems I Solved, Research & Key Engineering Learnings

While researching and hardening this backend from a basic prototype into a production-style engine, I solved the following real backend problems:

| Area | Problem Discovered | Solution & What I Learned |
| :--- | :--- | :--- |
| **Hibernate JDBC Batching** | `GenerationType.IDENTITY` forces Hibernate to execute `INSERT` immediately to get auto-increment IDs, silently disabling batch inserts. | Switched `PayrollRecord` and `PayrollRowError` to `GenerationType.SEQUENCE` (`allocationSize = 250`) paired with `hibernate.jdbc.batch_size=250`, `order_inserts=true`, and PostgreSQL `reWriteBatchedInserts=true`. |
| **Multi-Pass File I/O** | Originally, uploading and processing read the same CSV up to **5 times** (validate + hash + copy on upload, then row-count + process in worker). | Merged upload into **1 streaming pass** (`DigestInputStream` hashes while copying to staging, validates only header + first non-blank row, then atomic `Files.move`), and replaced worker row pre-counting with `CountingInputStream` + `Files.size()` byte progress. |
| **JPA Bulk Delete OOM** | Spring Data's derived `void deleteByJobId(UUID)` loads every matching entity into heap and executes $N$ individual `DELETE` statements—crashing `/void` on large jobs. | Replaced with `@Modifying(clearAutomatically = true, flushAutomatically = true) @Query("DELETE FROM ...")`, flushing `PayrollJob` state *before* clearing Hibernate's L1 persistence context so managed entities never detach unexpectedly. |
| **Memory-Safe Streaming** | `OFFSET` pagination degrades linearly on deep pages, and `open-in-view=true` keeps a DB connection checked out during slow client downloads. | Set `spring.jpa.open-in-view=false`, exported CSVs via `StreamingResponseBody` using keyset cursor pagination (`WHERE id > :lastId`), initialized cursor at `Long.MIN_VALUE`, and escaped leading `= + - @ \t \r` characters against CSV formula injection. |
| **Thread-Pool Hijacking** | `CallerRunsPolicy` made Tomcat HTTP threads run multi-minute CSV jobs synchronously when the pool/queue filled up. | Switched `payrollTaskExecutor` to `AbortPolicy()` returning **HTTP `503`** (`Retry-After: 5`), added compensating cleanup/rollback (`PROPAGATION_REQUIRES_NEW`) so rejected uploads/retries never leave ghost `QUEUED` jobs, and isolated `PayrollNotificationService` onto a separate `notificationTaskExecutor` bulkhead. |
| **Broken `@PostConstruct` Transactions** | `@Transactional` on `@PostConstruct` runs before Spring wraps the bean in an AOP proxy, silently disabling transactional rollback. | Moved startup recovery into [PayrollStartupRecovery.java](src/main/java/com/noorain/payroll/service/payroll/PayrollStartupRecovery.java) using `@EventListener(ApplicationReadyEvent.class)` and verified proxy wrapping with `AopUtils.isAopProxy(...)`. |
| **Security & Governance** | Public `/register` previously trusted client-supplied `role`, allowing anyone to register as `HR_ADMIN`. Also, uploaders could approve their own payroll runs. | Removed `role` from [RegisterRequest.java](src/main/java/com/noorain/payroll/dto/auth/RegisterRequest.java) (hardcoded `FINANCE_VIEWER`), added `HR_ADMIN`-only `POST /v1/admin/users`, added [AdminBootstrapRunner.java](src/main/java/com/noorain/payroll/config/AdminBootstrapRunner.java), and enforced Maker–Checker (`createdBy != approvedBy`) with `403` denial. |
| **Multi-Context Test Bug** | Two `@SpringBootTest` contexts sharing one named H2 DB (`create-drop`) reset sequences while Hibernate's `PooledOptimizer` cached ID blocks—producing negative IDs (`-248`). | Isolated each test Spring `ApplicationContext` with `jdbc:h2:mem:payroll_test_${random.uuid}` in `application-test.properties`. |

---

## Database Schema

```mermaid
erDiagram
    USERS {
        uuid id PK
        varchar email UK
        varchar full_name
        varchar password_hash
        varchar role
        timestamp created_at
    }
    PAYROLL_JOBS {
        uuid job_id PK
        bigint version
        varchar payroll_month
        varchar file_hash UK
        varchar file_path
        varchar job_status
        varchar approval_status
        int total_rows
        int processed_rows
        int success_count
        int failed_count
        varchar created_by
        varchar approved_by
        varchar voided_by
        timestamp created_at
    }
    PAYROLL_RECORDS {
        bigint id PK
        uuid job_id
        varchar employee_id
        varchar payroll_month
        decimal monthly_salary
        decimal working_days
        decimal present_days
        decimal bonus
        decimal net_salary
    }
    PAYROLL_ROW_ERRORS {
        bigint id PK
        uuid job_id
        int row_number
        varchar employee_id
        varchar error_code
        varchar error_message
        varchar raw_row_data
    }
    PAYROLL_NOTIFICATIONS {
        uuid id PK
        uuid job_id
        varchar title
        varchar message
        varchar type
        boolean is_read
        timestamp created_at
    }

    PAYROLL_JOBS ||--o{ PAYROLL_RECORDS : "tracks via job_id"
    PAYROLL_JOBS ||--o{ PAYROLL_ROW_ERRORS : "logs via job_id"
    PAYROLL_JOBS ||--o{ PAYROLL_NOTIFICATIONS : "emits completion for"
```

- **`payroll_records`** enforces a composite unique constraint `uk_employee_payroll_month (employee_id, payroll_month)` so no employee can be paid twice for the same month across different jobs.
- **`payroll_jobs`** enforces unique `file_hash` (`SHA-256(fileBytes + month)`) for upload idempotency; voiding appends `_VOIDED_{jobId}` after clearing child rows so corrected files can be re-uploaded cleanly.

---

## Project Structure (`com.noorain.payroll`)

```text
Automated-Payroll-Processing-System
├── .github/workflows/ci.yml                 # GitHub Actions CI (Test + Testcontainers + Docker)
├── Dockerfile                               # Multi-stage Java 21 non-root image
├── docker-compose.yml                       # PostgreSQL 16 + Redis 7 + App stack
├── pom.xml                                  # Maven build (Spring Boot 4.0.10, Java 21)
└── src
    ├── main/java/com/noorain/payroll
    │   ├── PayrollSystemApplication.java
    │   ├── config/                          # SecurityConfig, AsyncConfig, JwtFilter, Bootstrap, StorageHealth
    │   ├── controller/
    │   │   ├── HealthController.java
    │   │   ├── auth/                        # AuthController, AdminUserController
    │   │   ├── notification/                # NotificationController
    │   │   └── payroll/                     # PayrollController
    │   ├── dto/
    │   │   ├── ApiResponse.java
    │   │   ├── auth/                        # RegisterRequest, LoginRequest, CreateUserRequest, AuthUserResponse
    │   │   └── payroll/                     # PayrollJobResponse, Results, Summary, DownloadRow
    │   ├── entity/                          # PayrollJob, PayrollRecord, PayrollRowError, PayrollNotification, UserAccount
    │   ├── event/                           # PayrollProgressEvent, PayrollJobCompletedEvent
    │   ├── exception/                       # GlobalExceptionHandler + domain exceptions
    │   ├── metrics/                         # Micrometer PayrollMetrics
    │   ├── repository/                      # Spring Data JPA repositories + bulk JPQL & keyset queries
    │   └── service/
    │       ├── auth/                        # AuthService, JwtService
    │       ├── cache/                       # PayrollCacheService (Redis cache-aside)
    │       ├── notification/                # PayrollNotificationService
    │       └── payroll/                     # PayrollService, PayrollWorkerService, CsvReader, SSE, StartupRecovery, StandardMonthlyPayroll
    └── test/java/com/noorain/payroll        # 33 unit, MockMvc, security, actuator & Testcontainers tests
```

---

## Easy Step-by-Step Setup

### Option 1: Fastest Setup with Docker Compose *(Recommended)*

**Prerequisites:** [Docker Desktop](https://www.docker.com/products/docker-desktop/) installed and running.

1. **Clone the repository:**
   ```bash
   git clone https://github.com/Noorujoye/Automated-Payroll-Processing-System.git
   cd Automated-Payroll-Processing-System
   ```
2. **Start PostgreSQL 16, Redis 7, and the Payroll API:**
   ```bash
   docker compose up --build -d
   ```
3. **Verify everything is healthy:**
   - Health check: open `http://localhost:8080/actuator/health` → `{"status":"UP"}`
   - Interactive API docs (Swagger UI): open `http://localhost:8080/swagger-ui.html`
4. **Stop containers when done:**
   ```bash
   docker compose down
   ```

---

### Option 2: Local Setup Without Docker (Maven + Java 21)

**Prerequisites:** Java 21+, PostgreSQL 16 (running on `localhost:5432`), Redis 7 (optional—app degrades gracefully to PostgreSQL if Redis is stopped, though starting Redis enables summary caching).

1. **Create the PostgreSQL database:**
   ```sql
   CREATE DATABASE payroll_system;
   ```
2. **Run the application (uses `postgres` / `postgres` by default, or pass env vars):**
   - **Linux / macOS:**
     ```bash
     chmod +x mvnw
     ./mvnw spring-boot:run
     ```
   - **Windows PowerShell:**
     ```powershell
     .\mvnw.cmd spring-boot:run
     ```

> **Default Bootstrapped Admin (Development Only):**
> On first startup, `AdminBootstrapRunner` creates one `HR_ADMIN` account if none exists:
> - **Email:** `admin@payroll.local`
> - **Password:** `ChangeMeAdmin123!`
>
> Override `BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_PASSWORD`, and `JWT_SECRET` via environment variables in production.

---

## API Walkthrough (`curl`) & Sample Responses

### 1. Prepare a Sample CSV (`payroll.csv`)

Required headers (case-insensitive, UTF-8, max 150 MB):

```csv
employee_id,name,monthly_salary,working_days,present_days,bonus,payroll_month
E101,"Rahul, Kumar",60000,22,20,5000,2026-03
E102,Priya Sharma,80000,22,22,10000,2026-03
E103,Bad Record,-500,22,25,0,2026-03
```

### 2. Authenticate & Create a Second HR Admin (for Maker–Checker)

```bash
# Login as initial HR_ADMIN (Maker)
TOKEN=$(curl -s -X POST http://localhost:8080/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"admin@payroll.local","password":"ChangeMeAdmin123!"}' | jq -r '.data.token')

# Create a second HR_ADMIN (Checker)
CHECKER_TOKEN=$(curl -s -X POST http://localhost:8080/v1/admin/users \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"email":"checker@payroll.local","fullName":"Finance Lead","password":"StrongPassword123!","role":"HR_ADMIN"}' | jq -r '.data.token')
```

### 3. Upload CSV & Poll Status

```bash
JOB_ID=$(curl -s -X POST http://localhost:8080/v1/payroll/upload \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@payroll.csv" \
  -F "payroll_month=2026-03" | jq -r '.data.jobId')

curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/v1/payroll/jobs/$JOB_ID | jq
```

**Sample `GET /v1/payroll/jobs/{jobId}` Response:**

```json
{
  "success": true,
  "message": "Job status fetched successfully.",
  "data": {
    "jobId": "8a39d09d-6c19-486e-a859-d29b7541cb65",
    "payrollMonth": "2026-03",
    "status": "PARTIAL",
    "totalRows": 3,
    "processedRows": 3,
    "successCount": 2,
    "failedCount": 1,
    "progressPercentage": 100.0,
    "downloadReady": true,
    "errorSummary": "1 of 3 rows failed validation.",
    "durationMs": 42,
    "rowsPerSecond": 71.43,
    "approvalStatus": "PENDING_APPROVAL",
    "createdBy": "admin@payroll.local"
  }
}
```

### 4. Download Results / Errors & Approve or Void

```bash
# Stream calculated payouts CSV & structured error report CSV
curl -H "Authorization: Bearer $TOKEN" -OJ http://localhost:8080/v1/payroll/jobs/$JOB_ID/download
curl -H "Authorization: Bearer $TOKEN" -OJ http://localhost:8080/v1/payroll/jobs/$JOB_ID/errors/download

# Approve using second HR_ADMIN (self-approval by uploader returns 403 Forbidden)
curl -X POST -H "Authorization: Bearer $CHECKER_TOKEN" \
  http://localhost:8080/v1/payroll/jobs/$JOB_ID/approve
```

### Structured Row `error_code` Values

| `error_code` | Trigger Condition |
| :--- | :--- |
| `MISSING_REQUIRED_FIELD` | Blank `employee_id`, `name`, or missing `payroll_month` |
| `FIELD_LENGTH_EXCEEDED` | `employee_id` > 64 chars or `name` > 150 chars |
| `INVALID_MONTH` / `MONTH_MISMATCH` | Non-`YYYY-MM` date or row month differs from request month |
| `INVALID_NUMBER_FORMAT` | Non-numeric salary/days/bonus or > 2 decimals |
| `NEGATIVE_AMOUNT` | Negative `monthly_salary` or `bonus` |
| `INVALID_ATTENDANCE_DAYS` | `working_days <= 0`, `present_days < 0`, or `present_days > working_days` |
| `LIMIT_EXCEEDED` | Calculated `net_salary >= 10,000,000,000` |
| `DUPLICATE_IN_FILE` | Same `(employee_id, payroll_month)` repeated inside one CSV |
| `DUPLICATE_IN_MONTH` / `DB_CONSTRAINT_VIOLATION` | Employee already paid for that month in another job |
| `MALFORMED_ROW` | Truncated CSV row missing expected columns |

---

## Endpoint & Configuration Reference

### REST & Streaming Endpoints

| Method & Path | Access Role | Description |
| :--- | :--- | :--- |
| `GET /` | Public | Basic API health message |
| `POST /v1/auth/register` | Public | Self-register (always assigned `FINANCE_VIEWER`) |
| `POST /v1/auth/login` | Public | Login with email/password → returns JWT |
| `POST /v1/admin/users` | `HR_ADMIN` | Onboard new `HR_ADMIN` or `FINANCE_VIEWER` user |
| `POST /v1/payroll/upload` | `HR_ADMIN` | Upload CSV & queue job (`202`, `200` if duplicate, `503` if queue full) |
| `GET /v1/payroll/jobs` | `HR_ADMIN`, `FINANCE_VIEWER` | Paginated jobs (`VIA_DTO`) filtered by `payroll_month` / `status` |
| `GET /v1/payroll/jobs/{jobId}` | `HR_ADMIN`, `FINANCE_VIEWER` | Live job status, progress, throughput & audit fields |
| `GET /v1/payroll/jobs/{jobId}/summary` | `HR_ADMIN`, `FINANCE_VIEWER` | Payout totals (`COUNT`, `SUM`, `AVG`) cached in Redis |
| `GET /v1/payroll/jobs/{jobId}/results` | `HR_ADMIN`, `FINANCE_VIEWER` | Paginated records & errors (`search` by employee ID/name/message) |
| `GET /v1/payroll/jobs/{jobId}/download` | `HR_ADMIN`, `FINANCE_VIEWER` | Keyset-streamed calculated payroll CSV |
| `GET /v1/payroll/jobs/{jobId}/errors/download` | `HR_ADMIN`, `FINANCE_VIEWER` | Keyset-streamed row-error CSV with `error_code` |
| `GET /v1/payroll/jobs/{jobId}/stream` | `HR_ADMIN`, `FINANCE_VIEWER` | Real-time SSE progress stream (`15s` heartbeats) |
| `POST /v1/payroll/jobs/{jobId}/retry` | `HR_ADMIN` | Safe idempotent retry for `FAILED` or `PARTIAL` jobs |
| `POST /v1/payroll/jobs/{jobId}/approve` | `HR_ADMIN` (non-uploader) | Maker–checker approval of finished job |
| `POST /v1/payroll/jobs/{jobId}/void` | `HR_ADMIN` | Void unapproved job, clear rows in bulk, evict cache |
| `GET /v1/notifications`, `/unread-count`, `POST /{id}/read`, `/read-all` | `HR_ADMIN`, `FINANCE_VIEWER` | In-app job completion notifications |
| `GET /actuator/health`, `/liveness`, `/readiness`, `/info` | Public | Container probes (component details visible to authorized admins only) |
| `GET /actuator/metrics/**`, `/actuator/prometheus` | `HR_ADMIN` | Micrometer metrics & Prometheus scrape endpoint |

### Environment Variables

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `DB_URL` | `jdbc:postgresql://localhost:5432/payroll_system?reWriteBatchedInserts=true` | PostgreSQL JDBC URL |
| `DB_USERNAME` / `DB_PASSWORD` | `postgres` / `postgres` | PostgreSQL credentials |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | Redis connection settings |
| `JWT_SECRET` | Local dev fallback | HS256 signing key (32+ chars; **override in production**) |
| `UPLOAD_DIR` | `uploads/payroll` | Storage path for uploaded CSV files |
| `PAYROLL_EXECUTOR_CORE` / `MAX` / `QUEUE` | `2` / `4` / `50` | Worker thread pool & queue limits |
| `ENFORCE_MAKER_CHECKER` | `true` | Require approver to differ from uploader |
| `BOOTSTRAP_ADMIN_ENABLED` | `true` | Seed initial `HR_ADMIN` on empty DB |

---

## Testing, Observability & CI Pipeline

### Run the Test Suite

```bash
./mvnw clean test
```

- **32 Active Unit & MockMvc Integration Tests (H2 PostgreSQL Mode):** Verify RBAC privilege-escalation prevention, bootstrap idempotency, single-pass stream reads, Hibernate `Statistics` `0`-entity-delete bulk JPQL verification, 260-row multi-batch flushing, crash-retry idempotency, `503` queue backpressure, startup recovery, maker–checker audit trails, and Actuator/Prometheus metrics.
- **Testcontainers Integration Test ([PostgresAndRedisTestcontainersTest.java](src/test/java/com/noorain/payroll/integration/PostgresAndRedisTestcontainersTest.java)):** Exercises 260-row ingestion, Redis summary caching, Actuator `db` + `redis` health, and void cache eviction against real `postgres:16-alpine` and `redis:7-alpine` containers. Runs automatically when Docker is available (including CI) and skips cleanly when Docker is absent (`disabledWithoutDocker = true`).

### Observability Metrics Exposed
- `payroll.jobs.uploaded` (`outcome=accepted|duplicate|rejected_queue_full|invalid`)
- `payroll.rows.processed` (`outcome=success|failed`)
- `payroll.job.duration` (`status=COMPLETED|PARTIAL|FAILED`)
- `payroll.jobs.approved` / `payroll.jobs.voided`
- `payroll.executor.active.threads` & `payroll.executor.queue.size`

### Automated GitHub Actions CI ([ci.yml](.github/workflows/ci.yml))
On every push or Pull Request to `main`, GitHub Actions:
1. Sets up JDK 21 (Temurin) with Maven dependency caching.
2. Runs `./mvnw -B clean test` (running both H2 tests and live PostgreSQL 16 + Redis 7 Testcontainers).
3. Uploads Surefire test reports (`if: always()`), packages the JAR, validates `docker-compose.yml`, and builds the multi-stage Docker image.

---

## Honest Trade-Offs & Future Scaling Roadmap

This project intentionally prioritizes a clean, reliable single-node architecture first. Moving it to a multi-instance cloud cluster is the next logical evolution:

1. **Object Storage (S3 / MinIO):** Replace local volume storage (`uploads/payroll`) with S3/MinIO so any worker instance can read CSVs for retries across containers.
2. **Distributed Broker (RabbitMQ / Kafka):** Replace the in-memory `ThreadPoolTaskExecutor` queue with a durable broker + Dead Letter Queue (DLQ) so queued jobs survive container restarts and scale horizontally.
3. **Multi-Instance SSE (Redis Pub/Sub):** Broadcast `PayrollProgressEvent` over Redis Pub/Sub instead of a node-local `ConcurrentHashMap` so live progress works behind a load balancer.
4. **Database Migrations (Flyway):** Replace `spring.jpa.hibernate.ddl-auto=update` with versioned SQL migrations (`V1__init.sql`, etc.) for zero-risk production schema changes.
5. **Pluggable Tax & Deduction Engine:** Add multiple implementations of `PayrollCalculating` (progressive tax slabs, statutory deductions, contractor rules) and PDF payslip generation.
