# Banking Monolith Benchmark Architecture

This document defines a simple, benchmark-oriented banking system structured as a **modular monolith per technology**, each containing **three internal services (modules)**: `accounts`, `payments`, and `ledger`.

The goal is to implement the same architecture and business logic in both:

- **Laravel Rust** (1 monolith app with 3 internal services)
- **Spring Boot** (1 monolith app with 3 internal services)

Then compare them under identical workloads, infrastructure, data, and measurement.

---

## 1. Goals

Build a small but realistic banking system that can be benchmarked fairly.

The benchmark should measure:

- HTTP throughput
- Latency percentiles: p50, p95, p99
- Error rate
- CPU and memory usage
- Database connection usage
- Queue depth
- End-to-end payment journey performance
- Correctness under concurrency

This is not a production banking system. It is a controlled benchmark architecture.

---

## 2. High-Level Architecture

Each technology stack runs as a single deployable application containing three modular internal services that communicate in-process:

```text
                 ┌───────────────────────────────────────────┐
   Client ──────▶│       Banking Monolith (Rust / Java)      │
                 │                                           │
                 │  ┌───────────┐ ┌───────────┐ ┌─────────┐  │
                 │  │ accounts  │◀┤ payments  │▶│ ledger  │  │
                 │  │  service  │ │  service  │ │ service │  │
                 │  └─────┬─────┘ └─────┬─────┘ └────┬────┘  │
                 └────────┼─────────────┼────────────┼───────┘
                          │             │            │
                          └────── PostgreSQL ────────┘
                                        │
                                ┌───────┴────────┐
                                │ Redis (lists)  │
                                └────────────────┘
```

> **Note:** Redis is not on the critical path or used for caching—it only acts as a minimal queue broker for non-critical post-commit workers.

### Internal Services

| Service | Responsibility |
|---|---|
| `accounts` | Customers, accounts, balances, holds |
| `payments` | Payment initiation, orchestration, payment state |
| `ledger` | Immutable financial ledger, balance history, reconciliation |

### Shared infrastructure

| Component | Purpose |
|---|---|
| PostgreSQL | Primary database |
| Redis (lists) | Asynchronous events and queue processing (same broker for both stacks) |
| k6 / Gatling / Locust | Load testing |

---

## 3. Service Boundaries

Even though all three services live in the same monolith process, strict module boundaries are enforced.

### 3.1 `accounts` service

Owns:

- Customers
- Bank accounts
- Available balance
- Reserved balance
- Account holds

This service is the only module allowed to modify account balances and holds.

### 3.2 `payments` service

Owns:

- Payment lifecycle
- Payment idempotency
- Payment orchestration
- Payment events

It does **not** directly update account tables or balances. It calls the `accounts` service in-process to reserve, capture, release, or credit funds, and the `ledger` service in-process to record entries.

### 3.3 `ledger` service

Owns:

- Immutable ledger entries
- Debit and credit records
- Historical balances
- Reconciliation

This service is append-only from a business perspective.

---

## 4. Database Design

Each internal service owns its own tables. Do not bypass service boundaries to mutate another service's tables directly.

### 4.1 `accounts` service

```sql
CREATE TABLE customers (
  id UUID PRIMARY KEY,
  name TEXT NOT NULL,
  status TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE accounts (
  id UUID PRIMARY KEY,
  customer_id UUID NOT NULL REFERENCES customers(id),
  currency CHAR(3) NOT NULL,
  available_balance NUMERIC(20, 2) NOT NULL DEFAULT 0,
  reserved_balance NUMERIC(20, 2) NOT NULL DEFAULT 0,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE account_holds (
  id UUID PRIMARY KEY,
  account_id UUID NOT NULL REFERENCES accounts(id),
  payment_id UUID NOT NULL,
  amount NUMERIC(20, 2) NOT NULL,
  status TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_accounts_customer
  ON accounts (customer_id);

CREATE INDEX idx_holds_account
  ON account_holds (account_id);

CREATE INDEX idx_holds_payment
  ON account_holds (payment_id);
```

### 4.2 `payments` service

```sql
CREATE TABLE payments (
  id UUID PRIMARY KEY,
  source_account_id UUID NOT NULL,
  destination_account_id UUID NOT NULL,
  amount NUMERIC(20, 2) NOT NULL,
  currency CHAR(3) NOT NULL,
  status TEXT NOT NULL,
  idempotency_key TEXT UNIQUE,
  failure_reason TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE payment_events (
  id UUID PRIMARY KEY,
  payment_id UUID NOT NULL REFERENCES payments(id),
  event_type TEXT NOT NULL,
  payload JSONB NOT NULL,
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_payments_status
  ON payments (status);

CREATE INDEX idx_payments_source_account
  ON payments (source_account_id);

CREATE INDEX idx_payments_destination_account
  ON payments (destination_account_id);

CREATE INDEX idx_payment_events_payment
  ON payment_events (payment_id);
```

### 4.3 `ledger` service

```sql
CREATE TABLE ledger_entries (
  id UUID PRIMARY KEY,
  payment_id UUID NOT NULL,
  account_id UUID NOT NULL,
  direction TEXT NOT NULL,
  amount NUMERIC(20, 2) NOT NULL,
  currency CHAR(3) NOT NULL,
  entry_type TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ledger_account_created
  ON ledger_entries (account_id, created_at DESC);

CREATE INDEX idx_ledger_payment
  ON ledger_entries (payment_id);

CREATE INDEX idx_ledger_entry_type
  ON ledger_entries (entry_type);
```

---

## 5. API Contracts

Use JSON over HTTP.

All mutating endpoints should support an `Idempotency-Key` header.

```http
Idempotency-Key: 7d9f2c1e-8b2a-4b7e-9a1f-3a8e7b2f1c44
```

### 5.1 `accounts` service

#### Create account

```http
POST /accounts
```

Request:

```json
{
  "customer_id": "3f1b7b0e-1d6a-4a7d-8b7c-2a1f4b9e6c11",
  "currency": "EUR",
  "initial_balance": 1000.00
}
```

Response:

```json
{
  "id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
  "customer_id": "3f1b7b0e-1d6a-4a7d-8b7c-2a1f4b9e6c11",
  "currency": "EUR",
  "available_balance": 1000.00,
  "reserved_balance": 0.00,
  "status": "ACTIVE"
}
```

#### Get account

```http
GET /accounts/{account_id}
```

Response:

```json
{
  "id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
  "customer_id": "3f1b7b0e-1d6a-4a7d-8b7c-2a1f4b9e6c11",
  "currency": "EUR",
  "available_balance": 800.00,
  "reserved_balance": 200.00,
  "status": "ACTIVE"
}
```

#### Create hold

```http
POST /accounts/{account_id}/holds
```

Request:

```json
{
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "amount": 200.00,
  "currency": "EUR"
}
```

Response:

```json
{
  "hold_id": "b2c3d4e5-6f7a-8b9c-0d1e-2f3a4b5c6d7e",
  "account_id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
  "amount": 200.00,
  "status": "ACTIVE"
}
```

#### Capture hold

```http
POST /holds/{hold_id}/capture
```

Response:

```json
{
  "hold_id": "b2c3d4e5-6f7a-8b9c-0d1e-2f3a4b5c6d7e",
  "status": "CAPTURED"
}
```

#### Release hold

```http
POST /holds/{hold_id}/release
```

Response:

```json
{
  "hold_id": "b2c3d4e5-6f7a-8b9c-0d1e-2f3a4b5c6d7e",
  "status": "RELEASED"
}
```

### 5.2 `payments` service

#### Create payment

```http
POST /payments
```

Request:

```json
{
  "source_account_id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
  "destination_account_id": "1a2b3c4d-5e6f-7a8b-9c0d-1e2f3a4b5c6d",
  "amount": 200.00,
  "currency": "EUR"
}
```

Response:

```json
{
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "status": "COMPLETED",
  "amount": 200.00,
  "currency": "EUR"
}
```

#### Get payment

```http
GET /payments/{payment_id}
```

Response:

```json
{
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "status": "COMPLETED",
  "amount": 200.00,
  "currency": "EUR",
  "created_at": "2026-12-03T10:00:00Z"
}
```

#### Cancel payment

```http
POST /payments/{payment_id}/cancel
```

Response:

```json
{
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "status": "CANCELLED"
}
```

### 5.3 `ledger` service

#### Create ledger entries

```http
POST /ledger/entries
```

Request:

```json
{
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "entries": [
    {
      "account_id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
      "direction": "DEBIT",
      "amount": 200.00,
      "currency": "EUR",
      "entry_type": "PAYMENT"
    },
    {
      "account_id": "1a2b3c4d-5e6f-7a8b-9c0d-1e2f3a4b5c6d",
      "direction": "CREDIT",
      "amount": 200.00,
      "currency": "EUR",
      "entry_type": "PAYMENT"
    }
  ]
}
```

Response:

```json
{
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "entries_created": 2
}
```

#### Get balance history

```http
GET /accounts/{account_id}/balance-history
```

Response:

```json
{
  "account_id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
  "entries": [
    {
      "id": "e1f2a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a6b",
      "direction": "DEBIT",
      "amount": 200.00,
      "currency": "EUR",
      "entry_type": "PAYMENT",
      "created_at": "2026-12-03T10:00:00Z"
    }
  ]
}
```

#### Get payment ledger entries

```http
GET /payments/{payment_id}/entries
```

Response:

```json
{
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "entries": [
    {
      "account_id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
      "direction": "DEBIT",
      "amount": 200.00
    },
    {
      "account_id": "1a2b3c4d-5e6f-7a8b-9c0d-1e2f3a4b5c6d",
      "direction": "CREDIT",
      "amount": 200.00
    }
  ]
}
```

---

## 6. Payment Flow

This is the main benchmark journey, orchestrated in-process inside the monolith.

```text
1. Client → POST /payments (payments service)

2. payments service → accounts service (in-process)
   Reserve funds / create hold for source_account_id

3. accounts service
   Validates balance
   Creates hold
   Moves amount from available_balance to reserved_balance

4. payments service → ledger service (in-process)
   Record debit and credit entries

5. ledger service
   Creates debit entry
   Creates credit entry
   Commits both entries in one transaction

6. payments service → accounts service (in-process)
   Capture hold

7. accounts service
   Captures hold
   Reduces reserved_balance on source_account_id

8. payments service → accounts service (in-process)
   Credit destination_account_id

9. accounts service
   Validates destination account
   Increases available_balance on destination_account_id

10. payments service
    Marks payment as COMPLETED
    Commits the transaction
    Publishes PaymentCompleted event to the Redis queues (after commit)

11. notification-worker, audit-worker, reporting-worker
    Consume PaymentCompleted event from their respective Redis queues
```

---

## 7. State Machines

### Payment status

```text
PENDING
  ├── COMPLETED
  ├── FAILED
  └── CANCELLED
```

### Hold status

```text
ACTIVE
  ├── CAPTURED
  └── RELEASED
```

### Ledger entry direction

```text
DEBIT
CREDIT
```

---

## 8. Business Rules

### 8.1 Idempotency

A payment must be idempotent.

If the same `Idempotency-Key` is sent twice:

- Return the original payment result.
- Do not create a duplicate payment.
- Do not create duplicate holds.
- Do not create duplicate ledger entries.

### 8.2 Balance consistency

The following invariant must always hold:

```text
available_balance + reserved_balance = total_balance
```

### 8.3 Holds

A hold must:

- Reserve funds from `available_balance`
- Increase `reserved_balance`
- Be captured or released exactly once

### 8.4 Ledger

The ledger must be append-only.

For every completed payment:

```text
debit(source_account) == credit(destination_account)
```

### 8.5 Optimistic locking

Use optimistic locking on the account row.

```sql
UPDATE accounts
SET
  available_balance = available_balance - :amount,
  reserved_balance = reserved_balance + :amount,
  version = version + 1
WHERE
  id = :account_id
  AND version = :expected_version
  AND available_balance >= :amount;
```

If the update affects zero rows, retry or fail with a concurrency error.

---

## 9. Error Handling

| Scenario | HTTP status | Behavior |
|---|---:|---|
| Insufficient funds | `422` | Payment fails, no hold created |
| Account not found | `404` | Payment fails |
| Duplicate idempotency key | `200` or `201` | Return original result |
| Concurrent update conflict | `409` | Retry or fail safely |
| Ledger write failure | `500` | Payment remains pending or fails safely |
| Hold capture failure | `500` | Payment remains pending or fails safely |

---

## 10. Asynchronous Processing

Use a queue for non-critical work after payment completion.

Example events:

```json
{
  "event_type": "PAYMENT_COMPLETED",
  "payment_id": "d1f7a9b2-3c4d-4e5f-8a9b-1c2d3e4f5a6b",
  "source_account_id": "9a7d2b3e-4f5c-4b1d-8f2a-7c6d5e4f3b21",
  "destination_account_id": "1a2b3c4d-5e6f-7a8b-9c0d-1e2f3a4b5c6d",
  "amount": 200.00,
  "currency": "EUR",
  "occurred_at": "2026-12-03T10:00:00Z"
}
```

Queue consumers:

- Notification worker
- Audit worker
- Reporting worker

Both stacks use **Redis lists** as the only broker, so the benchmark compares the frameworks, not different brokers. Redis lists are what the Laravel Rust `redis` queue driver uses (`QUEUE_CONNECTION=redis`).

| Setting | Value |
|---|---|
| Queues | `notification`, `audit`, `reporting` (one Redis list per worker) |
| Producer | One job per queue for each event, pushed with `RPUSH` (3 pushes per completed payment) |
| Consumer | Blocking pop, one job processed at a time |
| Delivery | At-least-once: a job is removed only after it is handled |
| Redis database | Dedicated to queues (DB 0), separate from any cache |

How each stack meets this:

- **Laravel Rust:** the built-in `redis` queue driver. Jobs are pushed to the list and held in a reserved sorted set while a worker runs them; run workers with `laravel queue:work`.
- **Spring Boot:** Spring Data Redis. Push with `RPUSH`, consume with `BLMOVE <queue> <queue>:processing`, and `LREM` the job from the processing list after it is handled.

The two drivers do not issue exactly the same Redis commands per job. Record Redis commands per second (`INFO commandstats`) alongside the other KPIs so that difference is visible in the report.

### 10.1 Publish after commit

Events are published **only after the database transaction has committed**:

1. The payment transaction commits (payment status, hold capture, ledger entries, `payment_events` row).
2. The application then pushes the jobs to the Redis lists.
3. The HTTP response is returned after the pushes complete.

Rules:

- Never push to Redis inside the database transaction. A rolled-back payment must never produce an event.
- A failed push does not fail or roll back the payment. Log it as `payment_event_publish_failed` with the payment ID, so failures can be counted from the logs after the run.
- No outbox relay. The `payment_events` row is the durable record; losing an event on a crash between commit and the push is acceptable for this benchmark because consumers do non-critical work.

Keep the consumer logic simple: pop, log or increment a counter, acknowledge.

---

## 11. Implementation Matrix

| Component | Laravel Rust | Spring Boot |
|---|---|---|
| Language | Rust | Java 21 |
| Web framework | Laravel Rust | Spring Web |
| Database | PostgreSQL | PostgreSQL |
| ORM | Laravel Rust ORM | Spring Data JPA or jOOQ |
| Transactions | `db::transaction` | `@Transactional` |
| Queue | Redis lists via Laravel queues (`QUEUE_CONNECTION=redis`) | Redis lists via Spring Data Redis (`RPUSH` / `BLMOVE`) |
| Event publishing | After commit | After commit (`@TransactionalEventListener(phase = AFTER_COMMIT)`) |
| Idempotency | Database unique key | Database unique key |
| Optimistic locking | Version column | Version column |
| Load testing | k6 | k6 |
| Build | `cargo build --release` | `mvn spring-boot:run` |
| Runtime | Native binary | JVM |

---

## 12. Benchmark Scenarios

Run the same scenarios for both implementations.

### 12.1 Baseline HTTP

Purpose: measure framework overhead without database work.

```text
GET /api/version
```

Load:

```text
100 RPS
500 RPS
1,000 RPS
5,000 RPS
```

Duration:

```text
5 minutes per load level
```

### 12.2 Read-heavy

Purpose: measure database reads, serialization, and HTTP overhead.

```text
80% GET /accounts/{id}
20% GET /accounts/{id}/balance-history
```

Load:

```text
100 RPS
500 RPS
1,000 RPS
5,000 RPS
```

Duration:

```text
10 minutes per load level
```

### 12.3 Write-heavy

Purpose: measure transactional writes, locking, and database pressure.

```text
POST /payments
POST /accounts/{id}/holds
POST /holds/{id}/capture
POST /ledger/entries
```

Load:

```text
50 payments/s
100 payments/s
250 payments/s
500 payments/s
1,000 payments/s
```

Duration:

```text
10 minutes per load level
```

### 12.4 End-to-end journey

Purpose: measure the full payment flow across all three internal services.

```text
POST /payments
  → create hold
  → create ledger entries
  → capture hold
  → publish event
  → consume event
```

Load:

```text
10 payments/s
50 payments/s
100 payments/s
250 payments/s
500 payments/s
```

Duration:

```text
15–30 minutes per load level
```

---

## 13. KPIs

Measure both service-level and journey-level KPIs.

| KPI | Description |
|---|---|
| Throughput | Requests per second or payments per second |
| p50 latency | Median latency |
| p95 latency | 95th percentile latency |
| p99 latency | 99th percentile latency |
| Error rate | Percentage of failed requests |
| CPU usage | CPU cores consumed |
| Memory usage | RSS or heap usage |
| DB connections | Active and idle connections per application |
| Queue depth | Jobs waiting in each queue |
| Queue drain time | Time for all queues to empty after load stops |
| Redis commands | Redis commands per second, by command |
| Payments per second | Successful end-to-end payments |
| Consistency errors | Duplicate payments, incorrect balances, missing ledger entries |

---

## 14. Benchmark Rules

For a fair comparison:

1. Use the same hardware or the same Kubernetes node pool.
2. Use the same PostgreSQL version and configuration.
3. Use the same database schema and indexes.
4. Use the same seed data.
5. Use the same API contracts.
6. Use the same business logic.
7. Use the same load generator.
8. Run each scenario at least 3 times.
9. Report median results, not only the best run.
10. Measure warm steady-state performance, not only cold start.
11. Disable debug logging and profiling during benchmarking.
12. Measure CPU, memory, DB connections, and queue depth alongside latency.
13. Measure from outside the applications only (see section 16). Do not run tracing or in-app metrics during reported runs.
14. Test both isolated module endpoints and end-to-end journeys.

---

## 15. Suggested Load Profile

Start with a warm-up phase, then ramp gradually.

```text
Warm-up:      1 minute at 10% target load
Ramp-up:      5 minutes from 10% to 100% target load
Steady state: 10–30 minutes at target load
Cooldown:     2 minutes at 0 load
```

Example:

```text
Target: 250 payments/s

Warm-up:       25 payments/s for 1 minute
Ramp-up:       25 → 250 payments/s over 5 minutes
Steady state:  250 payments/s for 15 minutes
Cooldown:      0 payments/s for 2 minutes
```

---

## 16. Measurement

All KPIs are measured from outside the applications, with the same tools for both stacks. Neither application ships tracing or metrics instrumentation for the benchmark: Spring Boot gets Micrometer out of the box while Laravel Rust has no equivalent metrics, so in-app numbers would compare two different telemetry implementations, and their overhead would sit on the measured hot path.

| KPI | Source |
|---|---|
| Throughput, p50/p95/p99 latency, error rate | k6 (client-side) |
| CPU, memory | `docker stats` on the application container |
| DB connections | `pg_stat_activity`, grouped by `application_name` and `state` |
| Queue depth, queue drain time | `LLEN` on each Redis queue list, sampled during and after the run |
| Redis commands | `INFO commandstats`, reset with `CONFIG RESETSTAT` before each run |
| Consistency errors | SQL checks after the run (balances, holds, ledger debit = credit, no duplicate payments) |

Each application must set a distinct PostgreSQL `application_name` so its connections can be told apart.

Tracing (Laravel Rust's `opentelemetry` feature, Spring's Micrometer Tracing) may be enabled only in separate diagnostic runs to find a bottleneck. Never report numbers from a run with tracing enabled.

---

## 17. Repository Structure

```text
banking-benchmark/
├── common/
│   ├── openapi.yaml
│   └── k6/
│       ├── baseline.js
│       ├── read-heavy.js
│       ├── write-heavy.js
│       └── payment-journey.js
├── laravel-rust/
│   └── src/
│       ├── accounts/
│       ├── payments/
│       └── ledger/
├── spring-boot/
│   └── src/
│       ├── accounts/
│       ├── payments/
│       └── ledger/
├── infra/
│   ├── docker-compose.yml
│   ├── postgres/
│   └── redis/
└── reports/
```

---

## 18. Docker Compose Services

```yaml
services:
  postgres:
    image: postgres:18
    environment:
      POSTGRES_USER: banking
      POSTGRES_PASSWORD: banking
      POSTGRES_DB: banking
    ports:
      - "5432:5432"

  redis:
    image: redis:7
    ports:
      - "6379:6379"

  laravel-rust-app:
    build:
      context: ./laravel-rust
    ports:
      - "8080:8080"
    depends_on:
      - postgres
      - redis

  spring-boot-app:
    build:
      context: ./spring-boot
    ports:
      - "8180:8080"
    depends_on:
      - postgres
      - redis
```

---

## 19. Recommended Benchmark Report

For each implementation, produce a table like this:

| Scenario | Stack | Target load | Achieved RPS | p50 | p95 | p99 | Error rate | CPU | RAM | DB connections |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline | Laravel Rust | 1,000 RPS |  |  |  |  |  |  |  |  |
| Baseline | Spring Boot | 1,000 RPS |  |  |  |  |  |  |  |  |
| Read-heavy | Laravel Rust | 1,000 RPS |  |  |  |  |  |  |  |  |
| Read-heavy | Spring Boot | 1,000 RPS |  |  |  |  |  |  |  |  |
| Write-heavy | Laravel Rust | 250 payments/s |  |  |  |  |  |  |  |  |
| Write-heavy | Spring Boot | 250 payments/s |  |  |  |  |  |  |  |  |
| E2E journey | Laravel Rust | 100 payments/s |  |  |  |  |  |  |  |  |
| E2E journey | Spring Boot | 100 payments/s |  |  |  |  |  |  |  |  |

---

## 20. Initial Recommendation

Use this architecture to compare Laravel Rust and Spring Boot fairly.

For the first benchmark:

- Start with the `accounts` service.
- Then implement the `ledger` service.
- Then implement the `payments` service.
- Run baseline and read-heavy tests first.
- Add write-heavy and end-to-end tests after correctness is validated.

Do not optimize either implementation until both produce correct results under concurrent load.

The benchmark is only meaningful if both stacks implement the same:

- API
- Database schema
- Business rules
- Concurrency controls
- Measurement
- Infrastructure
- Load profile