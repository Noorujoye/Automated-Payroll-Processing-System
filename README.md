<div align="center">

# Automated Payroll Processing System

**Fault-tolerant full-stack payroll batch engine built with Java 21, Spring Boot 4, React 19, PostgreSQL 16, Redis 7, Nginx & Docker**

[![Payroll Backend CI](https://github.com/Noorujoye/Automated-Payroll-Processing-System/actions/workflows/ci.yml/badge.svg)](https://github.com/Noorujoye/Automated-Payroll-Processing-System/actions/workflows/ci.yml)
[![Deploy to Azure VM](https://github.com/Noorujoye/Automated-Payroll-Processing-System/actions/workflows/deploy.yml/badge.svg)](https://github.com/Noorujoye/Automated-Payroll-Processing-System/actions/workflows/deploy.yml)
![Java](https://img.shields.io/badge/Java-21-F89820?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0.10-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![React](https://img.shields.io/badge/React-19-61DAFB?style=flat-square&logo=react&logoColor=111827)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?style=flat-square&logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7-DC382D?style=flat-square&logo=redis&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?style=flat-square&logo=docker&logoColor=white)

</div>

---

An end-to-end **payroll batch ingestion, validation, Maker–Checker approval, and live telemetry platform**.  
It accepts monthly employee compensation CSVs (up to `150 MB`), computes SHA-256 digests in a single streaming pass to block duplicate runs, processes records in `250`-row JDBC batches without blocking Tomcat HTTP threads, isolates faulty rows without failing valid employees, streams live progress to the React operations console over Server-Sent Events (SSE), and deploys behind Nginx on a memory-constrained Azure Ubuntu VM.

<br/>

| Engineering Pillar | How It Is Implemented |
| :--- | :--- |
| **Throughput & Low RAM** | Single-pass `DigestInputStream` upload hashing, `SEQUENCE` (`allocationSize = 250`) JDBC batch inserts, keyset-cursor CSV exports (`id > lastId`), and bounded container memory for a `1 GiB` VM |
| **Financial & Data Integrity** | `BigDecimal` calculations, composite DB uniqueness `(employee_id, payroll_month)`, idempotent SHA-256 `file_hash`, and bulk JPQL cleanup on void/cancel |
| **Governance & Security** | Stateless JWT RBAC (`HR_ADMIN` / `FINANCE_VIEWER`), least-privilege public signup, database-enforced **Maker–Checker** peer approval, and CSV formula-injection escaping |
| **Live Full-Stack Operations** | React 19 + TypeScript + Tailwind v4 UI served via Nginx reverse proxy (`proxy_buffering off` for SSE), cooperative run cancellation, and Redis cache-aside summaries |

---

## Table of Contents

1. [What Problem This System Solves](#what-problem-this-system-solves)
2. [System Architecture & Job Lifecycle](#system-architecture--job-lifecycle)
3. [React Operations Console (`frontend/`)](#react-operations-console-frontend)
4. [Engineering Problems Solved, Research & Key Learnings](#engineering-problems-solved-research--key-learnings)
5. [Database Schema](#database-schema)
6. [Project Structure (`com.noorain.payroll` + `frontend`)](#project-structure-comnoorainpayroll--frontend)
7. [Setup & Cloud Deployment](#setup--cloud-deployment)
8. [API Walkthrough (`curl`) & Sample Responses](#api-walkthrough-curl--sample-responses)
9. [Endpoint & Configuration Reference](#endpoint--configuration-reference)
10. [Testing, Observability & CI/CD](#testing-observability--cicd)
11. [Trade-Offs & Scaling Roadmap](#trade-offs--scaling-roadmap)

---

## What Problem This System Solves

HR and finance teams export monthly salary and attendance CSVs (tens or hundreds of thousands of rows) that break naive synchronous CRUD controllers in production:

1. **HTTP Timeouts:** Parsing and inserting large CSVs inline blocks servlet threads and hits proxy/browser timeouts.
2. **All-or-Nothing Failures:** One invalid employee row (`present_days > working_days` or negative pay) must not reject thousands of valid payouts; valid records should commit while invalid rows get isolated with machine-readable error codes.
3. **Duplicate Payouts:** Network retries, accidental double uploads, or crash restarts must never pay the same employee twice for the same month.
4. **Memory Crashes (OOM):** `findAll()`, deep `OFFSET` pagination, or JPA derived deletes (`deleteByJobId`) load huge entity graphs onto JVM heap.
5. **Governance & Security Risks:** Floating-point math (`double`) loses precision, open `/register` endpoints must never escalate privileges to `HR_ADMIN`, and uploaders must not approve their own payroll runs.

---

## System Architecture & Job Lifecycle

### Full-Stack Request & Data Flow

```mermaid
flowchart LR
    Browser["Browser (React 19 + Vite SPA)"] -->|"HTTP / SSE (:80)"| Nginx["Nginx Reverse Proxy (160M upload, buffering off)"]
    Nginx -->|"Static SPA /assets/*"| Static["Compiled React Bundle"]
    Nginx -->|"/v1/* & /actuator/*"| Security["JwtAuthenticationFilter + SecurityConfig"]
    Security -->|"RBAC Checked"| Controller["REST Controllers"]
    Controller --> Service["PayrollService (Single-Pass Copy + SHA-256)"]
    Service -->|"Atomic Rename"| Disk["Upload Volume"]
    Service -->|"Save QUEUED Job"| PG[("PostgreSQL 16")]
    Service -->|"Async Dispatch (AbortPolicy -> 503)"| WorkerPool["payrollTaskExecutor (Core 2, Max 4, Queue 50)"]
    WorkerPool --> Worker["PayrollWorkerService (250-Row Batches + Cancel Check)"]
    Worker -->|"Batch JDBC Inserts (SEQUENCE, alloc=250)"| PG
    Worker -->|"PayrollProgressEvent"| SSE["PayrollSseService (15s Keepalive)"]
    Worker -->|"PayrollJobCompletedEvent"| NotifyPool["notificationTaskExecutor (Bulkhead)"]
    NotifyPool --> NotifySvc["PayrollNotificationService"]
    NotifySvc --> PG
    SSE -->|"Live SSE Stream"| Nginx
    Controller -->|"GET /summary"| Cache["PayrollCacheService (Cache-Aside)"]
    Cache <-->|"1h TTL / Evict on Retry & Void"| Redis[("Redis 7")]
    Cache -.->|"Graceful Fallback if Redis Down"| PG
    Controller -->|"GET /download (StreamingResponseBody)"| Stream["Keyset Cursor CSV Export (id > lastId)"]
    Stream --> PG
```

### Job Execution, Cancellation & Approval Lifecycle

```mermaid
stateDiagram-v2
    [*] --> QUEUED: Upload accepted (202)
    QUEUED --> PROCESSING: Worker picks up job
    QUEUED --> VOIDED: HR_ADMIN cancels queued run (sets FAILED + VOIDED)
    PROCESSING --> COMPLETED: All rows valid
    PROCESSING --> PARTIAL: Valid + invalid rows isolated
    PROCESSING --> FAILED: 0 valid rows / fatal error / crash recovery
    PROCESSING --> VOIDED: Cooperative cancel stops next batch (sets FAILED + VOIDED)
    FAILED --> QUEUED: HR_ADMIN retry (afterCommit)
    PARTIAL --> QUEUED: HR_ADMIN retry (skips already saved rows)

    COMPLETED --> APPROVED: Peer HR_ADMIN approves (Maker-Checker)
    PARTIAL --> APPROVED: Peer HR_ADMIN approves (Maker-Checker)
    COMPLETED --> VOIDED: HR_ADMIN voids (bulk JPQL delete)
    PARTIAL --> VOIDED: HR_ADMIN voids (bulk JPQL delete)
    FAILED --> VOIDED: HR_ADMIN voids
```

---

## React Operations Console (`frontend/`)

Built with **React 19**, **TypeScript**, **Vite 6**, **Tailwind CSS v4**, and **Lucide icons** without exposing internal database/Redis ports to users:

| Route | View | Key Capabilities |
| :--- | :--- | :--- |
| `/` | Overview Landing | Clean 3-stage pipeline summary and direct launch links |
| `/login` | Sign In / Viewer Signup | JWT login + self-service `FINANCE_VIEWER` registration |
| `/jobs` | Payroll Runs | KPI metrics, month & status filters, search, pagination, indeterminate live progress bars |
| `/jobs/:jobId` | Batch Detail & Live Stream | Real-time SSE progress, throughput (`rows/s`), validation summary, searchable records/errors, Approve / Void / Cancel / Retry actions & CSV exports |
| `/upload` | Upload Payroll CSV | Drag-and-drop uploader, payroll month picker, downloadable sample CSV |
| `/notifications` | Notifications | Unread filter, mark single/all read, direct links to target batch runs |
| `/team` | Team Access | Provision new `HR_ADMIN` / `FINANCE_VIEWER` accounts (admin-gated) |

---

## Engineering Problems Solved, Research & Key Learnings

| Area | Problem Discovered | Solution & Engineering Takeaway |
| :--- | :--- | :--- |
| **Hibernate JDBC Batching** | `GenerationType.IDENTITY` executes an immediate `INSERT` per row to fetch auto-increment keys, silently disabling JDBC batching. | Switched `PayrollRecord` & `PayrollRowError` to `GenerationType.SEQUENCE` (`allocationSize = 250`) paired with `hibernate.jdbc.batch_size=250`, `order_inserts=true`, and PostgreSQL `reWriteBatchedInserts=true`. |
| **Multi-Pass File I/O** | Initial prototype read the same CSV up to **5 times** across upload hashing, validation, row counting, and processing. | Merged upload into **1 streaming pass** (`DigestInputStream` hashes while writing `.staging-{jobId}.csv`, validates headers + first row only, then atomic `Files.move`) and replaced worker pre-counting with `CountingInputStream` + `Files.size()` byte progress. |
| **JPA Bulk Delete OOM** | Derived `deleteByJobId(UUID)` loads every matching child row into JVM heap before executing $N$ individual `DELETE` statements. | Replaced with `@Modifying(clearAutomatically = true, flushAutomatically = true) @Query("DELETE FROM ...")`, flushing `PayrollJob` updates before clearing the L1 persistence context. |
| **Cooperative Run Cancellation** | Killing an active worker thread mid-batch risks corrupting DB transactions, while calling `save()` on `PayrollJob` from an HTTP thread causes `@Version` optimistic lock races with the worker. | Combined an in-memory cancellation registry (`workerService.requestCancellation`) checked between batches with a targeted `@Modifying` `markCancelRequested(...)` update, clearing partial rows and suffixing `fileHash` (`_CANCELLED_{jobId}`) so corrected files can be re-uploaded. |
| **Memory-Safe Streaming** | `OFFSET` queries degrade on deep pages, and `open-in-view=true` pins DB connections across slow HTTP downloads. | Disabled OSIV (`spring.jpa.open-in-view=false`), streamed CSV downloads with `StreamingResponseBody` + keyset cursor (`WHERE id > :lastId` from `Long.MIN_VALUE`), and neutralized leading `= + - @ \t \r` against CSV formula injection. |
| **Thread-Pool Backpressure** | `CallerRunsPolicy` forces Tomcat HTTP threads to execute heavy CSV batches synchronously when the queue fills. | Configured `AbortPolicy()` returning **HTTP `503`** (`Retry-After: 5`), compensating `PROPAGATION_REQUIRES_NEW` rollback so rejected runs never leave ghost `QUEUED` rows, and isolated notifications onto a separate `notificationTaskExecutor` bulkhead. |
| **Startup Recovery Proxying** | `@Transactional` on `@PostConstruct` executes before Spring wraps the bean in a transaction proxy. | Moved recovery into [PayrollStartupRecovery.java](src/main/java/com/noorain/payroll/service/payroll/PayrollStartupRecovery.java) on `ApplicationReadyEvent` and verified proxy wrapping with `AopUtils.isAopProxy(...)`. |
| **RBAC & Maker–Checker** | Open `/register` trusting client roles enables privilege escalation; self-approval breaks dual-control governance. | Locked [RegisterRequest.java](src/main/java/com/noorain/payroll/dto/auth/RegisterRequest.java) to `FINANCE_VIEWER`, added `HR_ADMIN`-only `POST /v1/admin/users`, added [AdminBootstrapRunner.java](src/main/java/com/noorain/payroll/config/AdminBootstrapRunner.java), and enforced `createdBy != approvedBy`. |
| **1 GiB Cloud RAM & Nginx SSE** | Default Nginx response buffering stalls real-time SSE chunks, and unbounded JVM/Postgres/Redis defaults OOM on a `1 GiB` VM. | Configured [nginx.conf](frontend/nginx.conf) with `client_max_body_size 160M`, `proxy_buffering off`, and `proxy_read_timeout 1800s`; bounded `docker-compose.prod.yml` limits (`220m` Postgres `shared_buffers=64MB`, `64m` Redis `--maxmemory 48mb`, `512m` JVM `-XX:MaxRAMPercentage=70.0`, `64m` Nginx). |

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
        boolean cancel_requested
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

- **`payroll_records`** enforces composite uniqueness `uk_employee_payroll_month (employee_id, payroll_month)` so no employee can be paid twice for the same month across batches.
- **`payroll_jobs`** enforces unique `file_hash` (`SHA-256(fileBytes + month)`) for upload idempotency; voiding or cancelling appends `_VOIDED_{jobId}` / `_CANCELLED_{jobId}` after deleting child rows so corrected CSVs can be re-uploaded.

---

## Project Structure (`com.noorain.payroll` + `frontend`)

```text
Automated-Payroll-Processing-System
├── .github/workflows/
│   ├── ci.yml                               # Push/PR CI: Maven tests, Testcontainers, Docker build
│   └── deploy.yml                           # Manual workflow_dispatch SSH deploy to Azure VM
├── .env.example                             # Template for server-only production secrets
├── Dockerfile                               # Multi-stage Java 21 non-root image
├── docker-compose.yml                       # Local development stack (Postgres, Redis, Spring Boot)
├── docker-compose.prod.yml                  # 1 GiB-safe full-stack production Compose (private DB/Redis + Nginx :80)
├── pom.xml                                  # Spring Boot 4.0.10, Java 21
├── frontend/
│   ├── Dockerfile                           # Multi-stage Node 22 build -> Nginx 1.27 Alpine
│   ├── nginx.conf                           # SPA routing, 160M upload limit & SSE reverse proxy
│   ├── package.json                         # React 19, TypeScript, Vite 6, Tailwind v4, React Router 7
│   └── src/
│       ├── components/                      # AppShell, BrandMark, ConfirmModal, MetricTile, StatusBadge, Toast
│       ├── context/AuthContext.tsx
│       ├── lib/                             # api.ts, format.ts
│       └── pages/                           # Landing, Login, JobsList, JobDetail, UploadPayroll, Notifications, TeamAccess
└── src
    ├── main/java/com/noorain/payroll
    │   ├── PayrollSystemApplication.java
    │   ├── config/                          # SecurityConfig, AsyncConfig, OpenApiConfig, JwtAuthenticationFilter, AdminBootstrapRunner, PayrollStorageHealthIndicator
    │   ├── controller/                      # HealthController, AuthController, AdminUserController, NotificationController, PayrollController
    │   ├── dto/                             # ApiResponse + auth & payroll records
    │   ├── entity/                          # PayrollJob, PayrollRecord, PayrollRowError, PayrollNotification, UserAccount
    │   ├── event/                           # PayrollProgressEvent, PayrollJobCompletedEvent
    │   ├── exception/                       # GlobalExceptionHandler + domain exceptions
    │   ├── metrics/PayrollMetrics.java      # Custom Micrometer counters & gauges
    │   ├── repository/                      # JPA repositories, bulk JPQL & keyset cursor queries
    │   └── service/                         # auth, cache (Redis), notification, payroll worker, SSE, startup recovery
    └── test/java/com/noorain/payroll        # 12 test suites (35 unit, MockMvc, security, actuator & Testcontainers tests)
```

---

## Setup & Cloud Deployment

### Option 1: Full-Stack App via Production Docker Compose *(Recommended)*

Serves the compiled **React UI + Nginx + Spring Boot API + PostgreSQL 16 + Redis 7** behind `http://localhost` (port `80`):

1. **Clone and create a local `.env` from the template:**
   ```bash
   git clone https://github.com/Noorujoye/Automated-Payroll-Processing-System.git
   cd Automated-Payroll-Processing-System
   cp .env.example .env
   ```
2. **Edit `.env`** with random `DB_PASSWORD`, `REDIS_PASSWORD`, a 32+ char `JWT_SECRET`, and `CORS_ALLOWED_ORIGINS=http://localhost`.
3. **Build and launch:**
   ```bash
   docker compose -f docker-compose.prod.yml up -d --build
   ```
4. **Open the app:** `http://localhost` (or `http://localhost/actuator/health` -> `{"status":"UP"}`).

---

### Option 2: Local Hot-Reload Development (`Maven` + `Vite`)

Run PostgreSQL & Redis via `docker-compose.yml` (or locally), then run Spring Boot and Vite side-by-side:

```bash
# Terminal 1: Start Postgres, Redis & backend (uses local defaults in application.properties)
docker compose up -d postgres redis
./mvnw spring-boot:run        # Windows PowerShell: .\mvnw.cmd spring-boot:run

# Terminal 2: Start React dev server (proxies /v1 and /actuator to :8080)
cd frontend && npm install && npm run dev
```

- **Frontend UI:** `http://localhost:5173`
- **Swagger UI:** `http://localhost:8080/swagger-ui.html`
- **Default local `HR_ADMIN` bootstrap:** `admin@payroll.local` / `ChangeMeAdmin123!`

---

### Option 3: Production Deployment on Azure Ubuntu VM (`1 GiB` RAM)

Designed for zero-cost **Azure for Students** (`Standard_B2ats_v2`, 2 vCPU, 1 GiB RAM, ports `22/80/443`):

1. **Add a 2 GB swapfile** before building so Maven and Vite compilations never hit OOM on 1 GiB RAM, then install Docker Engine + Compose.
2. **Keep `.env` strictly on the VM** (`chmod 600 .env`) with `openssl rand -hex 32` secrets and `CORS_ALLOWED_ORIGINS=http://<VM_HOST>`.
3. **Deploy:** `docker compose -f docker-compose.prod.yml up -d --build`.
4. **One-click redeploy via [deploy.yml](.github/workflows/deploy.yml):** Add repository secrets `AZURE_VM_HOST`, `AZURE_VM_USER`, and `AZURE_SSH_KEY`, then trigger **Actions -> Deploy to Azure VM -> Run workflow**.

---

## API Walkthrough (`curl`) & Sample Responses

### 1. Sample CSV (`payroll.csv`)

Required headers (case-insensitive, UTF-8, max `150 MB`):

```csv
employee_id,name,monthly_salary,working_days,present_days,bonus,payroll_month
E101,"Rahul, Kumar",60000,22,20,5000,2026-03
E102,Priya Sharma,80000,22,22,10000,2026-03
E103,Bad Record,-500,22,25,0,2026-03
```

### 2. Authenticate, Upload & Inspect Live Status

```bash
# Login as initial HR_ADMIN (Maker)
TOKEN=$(curl -s -X POST http://localhost/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"admin@payroll.local","password":"ChangeMeAdmin123!"}' | jq -r '.data.token')

# Create peer HR_ADMIN (Checker)
CHECKER_TOKEN=$(curl -s -X POST http://localhost/v1/admin/users \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"email":"checker@payroll.local","fullName":"Finance Lead","password":"StrongPassword123!","role":"HR_ADMIN"}' | jq -r '.data.token')

# Queue CSV upload
JOB_ID=$(curl -s -X POST http://localhost/v1/payroll/upload \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@payroll.csv" \
  -F "payroll_month=2026-03" | jq -r '.data.jobId')

curl -s -H "Authorization: Bearer $TOKEN" http://localhost/v1/payroll/jobs/$JOB_ID | jq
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
    "createdBy": "admin@payroll.local",
    "cancelRequested": false
  }
}
```

### 3. Download Exports & Approve (Maker–Checker)

```bash
# Stream payout CSV & error report CSV
curl -H "Authorization: Bearer $TOKEN" -OJ http://localhost/v1/payroll/jobs/$JOB_ID/download
curl -H "Authorization: Bearer $TOKEN" -OJ http://localhost/v1/payroll/jobs/$JOB_ID/errors/download

# Approve using second HR_ADMIN (self-approval by uploader returns 403 Forbidden)
curl -X POST -H "Authorization: Bearer $CHECKER_TOKEN" \
  http://localhost/v1/payroll/jobs/$JOB_ID/approve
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
| `POST /v1/auth/login` | Public | Login with email/password -> returns JWT |
| `POST /v1/admin/users` | `HR_ADMIN` | Provision new `HR_ADMIN` or `FINANCE_VIEWER` user |
| `POST /v1/payroll/upload` | `HR_ADMIN` | Upload CSV & queue job (`202`, `200` if duplicate, `503` if queue full) |
| `GET /v1/payroll/jobs` | `HR_ADMIN`, `FINANCE_VIEWER` | Paginated jobs filtered by `payroll_month` / `status` |
| `GET /v1/payroll/jobs/{jobId}` | `HR_ADMIN`, `FINANCE_VIEWER` | Live job status, progress, throughput & audit fields |
| `GET /v1/payroll/jobs/{jobId}/summary` | `HR_ADMIN`, `FINANCE_VIEWER` | Payout totals (`COUNT`, `SUM`, `AVG`) cached in Redis |
| `GET /v1/payroll/jobs/{jobId}/results` | `HR_ADMIN`, `FINANCE_VIEWER` | Paginated records & errors (`search` by ID/name/message) |
| `GET /v1/payroll/jobs/{jobId}/download` | `HR_ADMIN`, `FINANCE_VIEWER` | Keyset-streamed calculated payroll CSV |
| `GET /v1/payroll/jobs/{jobId}/errors/download` | `HR_ADMIN`, `FINANCE_VIEWER` | Keyset-streamed row-error CSV with `error_code` |
| `GET /v1/payroll/jobs/{jobId}/stream` | `HR_ADMIN`, `FINANCE_VIEWER` | Real-time SSE progress stream (`15s` heartbeats) |
| `POST /v1/payroll/jobs/{jobId}/cancel` | `HR_ADMIN` | Cooperatively cancel a `QUEUED` or `PROCESSING` run and clear partial rows |
| `POST /v1/payroll/jobs/{jobId}/retry` | `HR_ADMIN` | Safe idempotent retry for `FAILED` or `PARTIAL` jobs |
| `POST /v1/payroll/jobs/{jobId}/approve` | `HR_ADMIN` (non-uploader) | Maker–checker approval of finished job |
| `POST /v1/payroll/jobs/{jobId}/void` | `HR_ADMIN` | Void unapproved job, clear rows in bulk, evict cache |
| `GET /v1/notifications`, `/unread-count`, `POST /{id}/read`, `/read-all` | `HR_ADMIN`, `FINANCE_VIEWER` | In-app job completion notifications |
| `GET /actuator/health`, `/liveness`, `/readiness`, `/info` | Public | Container probes (component details visible to admins only) |
| `GET /actuator/metrics/**`, `/actuator/prometheus` | `HR_ADMIN` | Micrometer metrics & Prometheus scrape endpoint |

### Environment Variables

| Variable | Default / Required | Purpose |
| :--- | :--- | :--- |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | `postgres` (`required` in prod) | PostgreSQL connection settings |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `localhost` / `6379` (`required` in prod) | Redis cache connection & auth |
| `JWT_SECRET` | Local dev fallback (`required` in prod) | HS256 signing secret (32+ chars) |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://localhost:3000` | Comma-separated allowed browser origins |
| `UPLOAD_DIR` | `uploads/payroll` | Storage path for uploaded CSV files |
| `PAYROLL_EXECUTOR_CORE` / `MAX` / `QUEUE` | `2` / `4` / `50` | Async worker pool & queue capacity |
| `ENFORCE_MAKER_CHECKER` | `true` | Require approver to differ from uploader |
| `BOOTSTRAP_ADMIN_ENABLED` / `EMAIL` / `NAME` / `PASSWORD` | `true` / `admin@payroll.local` | Initial `HR_ADMIN` seed on empty DB |

---

## Testing, Observability & CI/CD

### Run the Test Suite & Frontend Build

```bash
# Backend unit, MockMvc & Testcontainers tests (35 tests)
./mvnw clean test

# Frontend TypeScript check & production build
cd frontend && npm ci && npm run build
```

- **34 Unit & MockMvc Integration Tests (H2 PostgreSQL Mode):** Verify RBAC privilege-escalation prevention, bootstrap idempotency, single-pass upload hashing, cooperative run cancellation, Hibernate `Statistics` `0`-entity-delete bulk JPQL verification, 260-row batch flushing, retry idempotency, `503` backpressure, startup recovery, maker–checker audit trails, and Actuator/Prometheus metrics.
- **Testcontainers Integration Test ([PostgresAndRedisTestcontainersTest.java](src/test/java/com/noorain/payroll/integration/PostgresAndRedisTestcontainersTest.java)):** Exercises 260-row ingestion, Redis summary caching, Actuator `db` + `redis` health, and void cache eviction against real `postgres:16-alpine` and `redis:7-alpine` containers (`disabledWithoutDocker = true`).

### Observability Metrics Exposed
- `payroll.jobs.uploaded` (`outcome=accepted|duplicate|rejected_queue_full|invalid`)
- `payroll.rows.processed` (`outcome=success|failed`)
- `payroll.job.duration` (`status=COMPLETED|PARTIAL|FAILED`)
- `payroll.jobs.approved` / `payroll.jobs.voided`
- `payroll.executor.active.threads` & `payroll.executor.queue.size`

### Automated GitHub Actions Pipelines
- **[CI (ci.yml)](.github/workflows/ci.yml):** Runs on every push/PR to `main` — JDK 21 setup, `./mvnw -B clean test`, Surefire report upload, JAR packaging, `docker compose config -q`, and production Docker image build.
- **[Deploy (deploy.yml)](.github/workflows/deploy.yml):** Manual `workflow_dispatch` SSH deployment pulling the target branch on the Azure VM and running `docker compose -f docker-compose.prod.yml up -d --build`.

---

## Trade-Offs & Scaling Roadmap

This project intentionally prioritizes a deterministic, low-footprint single-node architecture first. Scaling out across multiple nodes is the natural next step:

1. **Object Storage (S3 / Azure Blob / MinIO):** Replace shared volume storage (`uploads/payroll`) so retries work across horizontal replicas.
2. **Distributed Broker (RabbitMQ / Kafka):** Replace the in-memory `ThreadPoolTaskExecutor` queue with a durable broker + Dead Letter Queue (DLQ).
3. **Multi-Instance SSE (Redis Pub/Sub):** Broadcast `PayrollProgressEvent` across nodes instead of a node-local `ConcurrentHashMap`.
4. **Database Migrations (Flyway):** Replace `hibernate.ddl-auto=update` with versioned SQL migrations (`V1__init.sql`, etc.).
5. **Pluggable Tax & Deduction Rules:** Add additional `PayrollCalculating` strategies (progressive tax slabs, statutory deductions) and PDF payslip exports.
