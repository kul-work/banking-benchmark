# Spring Boot implementation

How this repository implements the banking monolith from [ARCHITECTURE.md](../ARCHITECTURE.md) and [common/openapi.yaml](../common/openapi.yaml) in Spring Boot.

The application is one process on port **8080**. The three modules (`accounts`, `payments`, `ledger`) call each other in-process. They do not call each other over HTTP. PostgreSQL is the system of record. Redis lists are the queue broker.

JSON field names are `snake_case` (`spring.jackson.property-naming-strategy=SNAKE_CASE`). Every banking route lives under `/api`, so the OpenAPI path `/accounts` is `/api/accounts` here. `GET /api/version` stays as specified for the baseline scenario.

## Stack

| Concern | Choice |
|---|---|
| Runtime | Java 21, Spring Boot 4.2 |
| HTTP | Spring Web, stateless on `/api/**` |
| Persistence | Spring Data JPA, PostgreSQL |
| Transactions | `@Transactional` on the service that owns the write |
| Locking | `@Version` on `accounts`; pessimistic write lock on `account_holds` |
| Validation | Jakarta Validation on request records |
| Errors | `ApiException` + `GlobalExceptionHandler` |
| Queues | Spring Data Redis lists (`RPUSH` / `BLMOVE` / `LREM`) |
| Idempotency | Unique `idempotency_key` on `payments` |
| Build | `mvn clean install`, run with `mvn spring-boot:run` |

`pom.xml` already has Web, Data JPA, Validation, Security, JDBC sessions, and the PostgreSQL driver. Add `spring-boot-starter-data-redis` when the queue producer and workers land. Leave Micrometer Tracing off for reported benchmark runs. Section 16 of the architecture measures KPIs from outside the process.

Datasource settings live in `application.properties` (template: `application.properties.default`):

```properties
spring.datasource.url=jdbc:postgresql://localhost:5432/banking
spring.datasource.username=postgres
spring.datasource.password=postgres
spring.jpa.open-in-view=false
spring.datasource.hikari.pool-name=spring-boot
```

Set the PostgreSQL `application_name` to `spring-boot` through the JDBC URL (`ApplicationName=spring-boot`) so `pg_stat_activity` can separate this process from Laravel Rust.

`ddl-auto` stays unset (Boot default `none` on PostgreSQL). Tables come from SQL that matches section 4 of the architecture, applied once to the shared `banking` database. Both stacks use that same schema, the same indexes, and the same seed.

## Package layout

```text
com.example.banking
├── BankingApplication
├── VersionController              GET /api/version
├── TableController                GET /tables          (local smoke only)
├── SchemaRepository
├── api
│   ├── ApiException
│   ├── ErrorCode
│   ├── ErrorResponse
│   └── GlobalExceptionHandler
├── http
│   ├── RequestIdFilter            X-Request-Id + MDC
│   └── SecurityConfig             /api/** stateless, CSRF off
├── accounts                       implemented
│   ├── Account, Customer, AccountHold, HoldStatus
│   ├── *Repository, AccountService, AccountController
│   └── dto
├── payments                       to add
│   ├── Payment, PaymentEvent, PaymentStatus
│   ├── PaymentRepository, PaymentService, PaymentController
│   └── dto
├── ledger                         to add
│   ├── LedgerEntry, LedgerDirection
│   ├── LedgerEntryRepository, LedgerService, LedgerController
│   └── dto
└── queue                          to add
    ├── PaymentCompleted
    ├── RedisQueuePublisher
    └── NotificationWorker, AuditWorker, ReportingWorker
```

Module ownership:

| Module | May write | Must not write |
|---|---|---|
| `accounts` | `customers`, `accounts`, `account_holds` | `payments`, `payment_events`, `ledger_entries` |
| `payments` | `payments`, `payment_events` | account balances, holds, ledger rows |
| `ledger` | `ledger_entries` (insert only) | anything else |

`payments` orchestrates. It calls `AccountService` and `LedgerService` as Spring beans inside one transaction.

## What is already in the tree

`accounts` is the only domain module present.

| Route | Status | Behavior |
|---|---|---|
| `POST /api/accounts` | done | 201, requires an existing customer |
| `GET /api/accounts/{id}` | done | 200, `status` is always `ACTIVE` |
| `POST /api/accounts/{id}/holds` | done | moves amount from available to reserved |
| `POST /api/holds/{id}/capture` | done | hold must be `ACTIVE`; reserved decreases, available stays reduced |
| `POST /api/holds/{id}/release` | done | reserved returns to available |
| `GET /api/version` | done | `{"spring-boot":"<version>"}` |
| `GET /tables` | smoke only | public table names; not part of the contract |

Hold transitions are `ACTIVE → CAPTURED` or `ACTIVE → RELEASED`, and only once. `AccountHoldRepository.findById` takes `PESSIMISTIC_WRITE`. A second settle returns `422 INVALID_HOLD_STATE`. A missing hold returns `404 HOLD_NOT_FOUND`. Currency must match the account (`422 CURRENCY_MISMATCH`). Insufficient available balance returns `422 INSUFFICIENT_FUNDS`. A lost `@Version` update returns `409 CONCURRENT_UPDATE`.

`AccountResponse.status` is the literal `"ACTIVE"`. The `accounts` table has no status column; the contract enum has a single value.

Still open on this module: the `Idempotency-Key` header (OpenAPI allows it on every mutating call), indexes from section 4, and a customer seed. There is no customer create endpoint. Insert customers with SQL before creating accounts.

## Schema

Column types follow section 4. Money is `NUMERIC(20, 2)` mapped to `BigDecimal`. Time is `TIMESTAMPTZ` mapped to `Instant`.

```text
customers (id, name, status, created_at)
accounts (id, customer_id, currency, available_balance, reserved_balance, version, created_at, updated_at)
account_holds (id, account_id, payment_id, amount, status, created_at, updated_at)
payments (id, source_account_id, destination_account_id, amount, currency, status, idempotency_key, failure_reason, created_at, updated_at)
payment_events (id, payment_id, event_type, payload, occurred_at)
ledger_entries (id, payment_id, account_id, direction, amount, currency, entry_type, created_at)
```

Indexes to create with the tables:

```sql
CREATE INDEX idx_accounts_customer ON accounts (customer_id);
CREATE INDEX idx_holds_account ON account_holds (account_id);
CREATE INDEX idx_holds_payment ON account_holds (payment_id);
CREATE UNIQUE INDEX uq_payments_idempotency ON payments (idempotency_key);
CREATE INDEX idx_payments_status ON payments (status);
CREATE INDEX idx_payments_source_account ON payments (source_account_id);
CREATE INDEX idx_payments_destination_account ON payments (destination_account_id);
CREATE INDEX idx_payment_events_payment ON payment_events (payment_id);
CREATE INDEX idx_ledger_account_created ON ledger_entries (account_id, created_at DESC);
CREATE INDEX idx_ledger_payment ON ledger_entries (payment_id);
CREATE INDEX idx_ledger_entry_type ON ledger_entries (entry_type);
```

Account and hold foreign keys match section 4. `payments.source_account_id` and `ledger_entries.account_id` stay plain UUIDs. The payments module does not join into account tables.

## API

Mutating routes accept an optional `Idempotency-Key` header (UUID). Validation failures use the same body as domain errors:

```json
{ "error": "INSUFFICIENT_FUNDS", "message": "Available balance is insufficient for the requested hold" }
```

| Method and path | Success | Module |
|---|---|---|
| `POST /api/accounts` | 201 `AccountResponse` | accounts |
| `GET /api/accounts/{account_id}` | 200 `AccountResponse` | accounts |
| `POST /api/accounts/{account_id}/holds` | 201 `CreateHoldResponse` | accounts |
| `POST /api/holds/{hold_id}/capture` | 200 `HoldStatusResponse` | accounts |
| `POST /api/holds/{hold_id}/release` | 200 `HoldStatusResponse` | accounts |
| `POST /api/payments` | 201 `CreatePaymentResponse` | payments |
| `GET /api/payments/{payment_id}` | 200 `PaymentResponse` | payments |
| `POST /api/payments/{payment_id}/cancel` | 200 `CancelPaymentResponse` | payments |
| `POST /api/ledger/entries` | 201 `CreateLedgerEntriesResponse` | ledger |
| `GET /api/accounts/{account_id}/balance-history` | 200 `AccountBalanceHistoryResponse` | ledger |
| `GET /api/payments/{payment_id}/entries` | 200 `PaymentLedgerEntriesResponse` | ledger |
| `GET /api/health` | 200 `{"status":"UP"}` | app |
| `GET /api/version` | 200 | app |

Request and response fields are the schemas in `common/openapi.yaml`. A repeated `Idempotency-Key` on `POST /api/payments` returns **200** with the original `CreatePaymentResponse` and creates nothing else.

## Payments

`PaymentStatus`: `PENDING`, `COMPLETED`, `FAILED`, `CANCELLED`.

`POST /api/payments` is the benchmark journey. `PaymentService.create` runs in one `@Transactional` method:

1. If `Idempotency-Key` is present and a payment with that key exists, return it. Do this before any hold or ledger write.
2. Load source and destination through `AccountService`. Missing account → `404 ACCOUNT_NOT_FOUND`. Same account on both sides, non-positive amount, or a currency other than both accounts → `422 VALIDATION_ERROR`. The payment row is not inserted.
3. Insert `payments` with status `PENDING` and the idempotency key.
4. `AccountService.createHold(sourceId, paymentId, amount, currency)`. Insufficient funds → `422 INSUFFICIENT_FUNDS`. The transaction rolls back, so the pending row does not remain.
5. `LedgerService.recordPayment(paymentId, sourceId, destinationId, amount, currency)` inserts one `DEBIT` and one `CREDIT`, both `entry_type = PAYMENT`, in this same transaction.
6. `AccountService.captureHold(holdId)`.
7. Set status `COMPLETED`. Insert `payment_events` with `event_type = PAYMENT_COMPLETED` and the event JSON as `payload`.
8. Commit.
9. After commit, push one job to each Redis list (`notification`, `audit`, `reporting`). Then return 201.

A push that fails is logged as `payment_event_publish_failed` with the payment id. The HTTP response stays 201. The payment is not rolled back. There is no outbox relay. `payment_events` is the durable record.

Publish with `TransactionSynchronizationManager.registerSynchronization` (`afterCommit`) or `@TransactionalEventListener(phase = AFTER_COMMIT)`. The Redis calls sit outside the database transaction. A rollback must not `RPUSH`.

`GET /api/payments/{id}` returns id, status, amount, currency, and `created_at`. Unknown id → `404`.

`POST /api/payments/{id}/cancel` is allowed only from `PENDING`. It releases the active hold, sets `CANCELLED`, and returns 200. `COMPLETED` or `FAILED` → `422 INVALID_PAYMENT_STATE`. Cancelling does not publish `PAYMENT_COMPLETED`.

Direct module endpoints (`POST /api/accounts/{id}/holds`, `POST /api/holds/{id}/capture`, `POST /api/ledger/entries`) stay public. The write-heavy scenario calls them on their own. The journey scenario calls only `POST /api/payments`.

## Ledger

`LedgerService` appends rows. It has no update or delete method.

`recordPayment` writes the pair:

| account | direction | amount | currency | entry_type |
|---|---|---|---|---|
| source | `DEBIT` | payment amount | payment currency | `PAYMENT` |
| destination | `CREDIT` | payment amount | payment currency | `PAYMENT` |

`POST /api/ledger/entries` accepts the OpenAPI body (`payment_id` plus `entries`, minimum two). Reject the batch with `422 LEDGER_UNBALANCED` unless, per currency, the sum of `DEBIT` equals the sum of `CREDIT`. Insert the batch in one transaction. Response is `{ "payment_id", "entries_created" }`.

`GET /api/accounts/{id}/balance-history` returns that account's entries ordered by `created_at` descending (the `idx_ledger_account_created` index). `GET /api/payments/{id}/entries` returns `account_id`, `direction`, and `amount` for that payment. A payment id with no rows returns 200 and an empty `entries` array. Balance history for an unknown account returns `404 ACCOUNT_NOT_FOUND` after `AccountService.get`.

Completed-payment invariant, checked by SQL after a run:

```text
sum(debit for payment) = sum(credit for payment)
available_balance + reserved_balance is unchanged by capture
capture decreases reserved_balance only
```

Capture already leaves `available_balance` reduced. The hold step did that move. Capture only clears the reserved amount. Release adds it back to available and clears reserved.

## Locking and errors

Account balance changes go through the managed `Account` entity so `@Version` increments. On `ObjectOptimisticLockingFailureException` the handler returns `409 CONCURRENT_UPDATE`. The journey does not retry inside the request. k6 sees the 409. A retry belongs to the client, which sends the same `Idempotency-Key`.

Hold settle keeps the pessimistic lock so two captures of one hold cannot both succeed.

| Case | HTTP | `error` |
|---|---:|---|
| Unknown customer | 404 | `CUSTOMER_NOT_FOUND` |
| Unknown account | 404 | `ACCOUNT_NOT_FOUND` |
| Unknown hold | 404 | `HOLD_NOT_FOUND` |
| Unknown payment | 404 | `PAYMENT_NOT_FOUND` |
| Insufficient available balance | 422 | `INSUFFICIENT_FUNDS` |
| Bad hold state | 422 | `INVALID_HOLD_STATE` |
| Bad payment state | 422 | `INVALID_PAYMENT_STATE` |
| Currency does not match the account | 422 | `CURRENCY_MISMATCH` |
| Unbalanced ledger batch | 422 | `LEDGER_UNBALANCED` |
| Bean validation or malformed JSON | 422 or 400 | `VALIDATION_ERROR` or `INVALID_REQUEST` |
| Version conflict | 409 | `CONCURRENT_UPDATE` |
| Same idempotency key | 200 | original payment body |

Add the new constants to `ErrorCode`. Keep `GlobalExceptionHandler` as the only place that maps exceptions to HTTP.

## Redis

| Setting | Value |
|---|---|
| URL | `redis://127.0.0.1:6379` |
| Database | `0` |
| Lists | `notification`, `audit`, `reporting` |
| Producer | `RPUSH` one payload per list after commit (3 pushes) |
| Consumer | `BLMOVE <queue> <queue>:processing RIGHT LEFT`, then `LREM` the payload from `<queue>:processing` after the handler returns |
| Handler | log the event and return; the work is non-critical |

Payload (same JSON on all three lists):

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

Run the three workers as separate processes (`--spring.profiles.active=worker` plus a queue name) so the benchmark can watch `LLEN` per list. They share this codebase and do not serve HTTP.

## HTTP baseline

`SecurityConfig` permits all of `/api/**`, uses `SessionCreationPolicy.STATELESS`, and disables CSRF on that matcher. The web chain (sessions, CSRF) covers `/tables` and `/hello` only. Benchmark traffic stays on the API chain.

`RequestIdFilter` copies a safe `X-Request-Id` into the response and into MDC, or generates one. It does not change business behavior.

`GET /api/health` returns `{"status":"UP"}` with no database call. `GET /api/version` is the baseline scenario in section 12.1. Keep both free of repository calls.

## Tests

Add `@SpringBootTest` + `MockMvc` cases before treating a module as done:

- Create hold, capture, release, and the balance columns after each step.
- Second capture of the same hold → 422, balances unchanged.
- Insufficient funds → 422, no hold row.
- Two payments with one idempotency key → one payment, one hold, two ledger rows, the second response is 200.
- Ledger batch whose debits and credits differ → 422, no rows.
- Cancel a `PENDING` payment → hold `RELEASED`, available balance restored, no Redis push. Use a test `RedisConnection` or a publisher fake.
- Optimistic conflict on the account version → 409.

## Run

PostgreSQL database `banking` and Redis on `127.0.0.1:6379` must already be up. Apply the schema, then:

```bash
cd spring-boot
mvn spring-boot:run
```

Smoke:

```bash
curl -s http://localhost:8080/api/version
curl -s http://localhost:8080/api/health
```

k6 from the repository root, after the accounts read path and the payment journey exist:

```bash
k6 run ./common/k6/spring-boot-baseline.js --summary-export=reports/spring-boot-baseline.json
```

The checked-in read-heavy script calls `GET /tables`. The scenario in section 12.2 is 80% `GET /api/accounts/{id}` and 20% `GET /api/accounts/{id}/balance-history`. Point that script at those routes when the ledger read exists.

## Implementation order

1. SQL schema and indexes on the shared database, plus a customer and account seed.
2. `Idempotency-Key` storage for any mutating accounts route that must not double-apply. Payment idempotency is the one the benchmark checks.
3. `ledger` entity, `recordPayment`, balance history, payment entries, `POST /api/ledger/entries`.
4. `payments` entity, `POST /api/payments` journey, get, cancel.
5. Redis publisher after commit and the three workers.
6. `GET /api/health`.
7. Service tests, then the k6 read-heavy, write-heavy, and journey scripts against `/api`.
