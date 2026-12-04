# Lavarel Rust vs. Spring Boot Java - vanilla perfomance benchmark

Fair performance benchmark comparing **Laravel Rust** and **Spring Boot** using an identical modular monolith banking architecture.

Each implementation runs as a single deployable application containing three internal services (`accounts`, `payments`, and `ledger`) backed by **PostgreSQL** and **Redis** (lists for async queues), and is load-tested with **k6**.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the full specification, database schema, business rules, KPIs, and measurement rules, and [common/openapi.yaml](common/openapi.yaml) for the shared API contract.

---

## Repository Structure

```text
banking-benchmark/
├── ARCHITECTURE.md          # Full benchmark architecture and methodology
├── common/
│   ├── openapi.yaml         # Shared OpenAPI specification
│   └── k6/                  # Load test scripts
│       ├── laravel-rust-baseline.js
│       ├── laravel-rust-readheavy.js
│       ├── spring-boot-baseline.js
│       └── spring-boot-readheavy.js
├── laravel-rust/            # Laravel Rust implementation (port 8000)
├── spring-boot/             # Spring Boot implementation (port 8080)
└── reports/                 # k6 JSON summaries and HTML reports
```

---

## Prerequisites

- **PostgreSQL** (shared database engine for both stacks)
- **Redis** (queue broker via Redis lists on DB `0`)
- **Laravel Rust**: Rust `1.100+`, Node.js & npm (for frontend assets), and optionally the `laravel` CLI
- **Spring Boot**: Java `21` and Maven
- **k6**: for running load tests and generating reports

---

## Running the Applications

### Laravel Rust (`http://localhost:8000`)

```bash
cd ./laravel-rust
```

Configure `.env` (see `.env.example` for `DATABASE_URL` and `REDIS_URL`), then run in development or production mode:

**Development:**

```bash
laravel dev
```

**Production (for benchmarking):**

```bash
npm run build
cargo build --release
cargo run --release
```

To run queue workers (Redis lists):

```bash
laravel queue:work
```

### Spring Boot (`http://localhost:8080`)

```bash
cd ./spring-boot
```

Configure `application.properties` (see `application.properties.default` for PostgreSQL and session settings), then build and run:

```bash
mvn clean install
mvn spring-boot:run
```

---

## Running Benchmarks (k6)

Run k6 from the repository root (`banking-benchmark/`). Each script includes a 60s warm-up followed by the measured load scenario, and writes an HTML report to `reports/`. Pass `--summary-export` to also save the JSON summary.

### Baseline HTTP (`GET /api/version`)

```bash
# Laravel Rust
k6 run ./common/k6/laravel-rust-baseline.js --summary-export=reports/laravel-rust-baseline.json

# Spring Boot
k6 run ./common/k6/spring-boot-baseline.js --summary-export=reports/spring-boot-baseline.json
```

### Read-Heavy

```bash
# Laravel Rust
k6 run ./common/k6/laravel-rust-readheavy.js --summary-export=reports/laravel-rust-readheavy.json

# Spring Boot
k6 run ./common/k6/spring-boot-readheavy.js --summary-export=reports/spring-boot-readheavy.json
```

Generated reports are saved under `reports/` (e.g. `reports/report.laravel-rust-baseline.html`, `reports/report.spring-boot-baseline.html`).

---

## Benchmark Rules (Summary)

To keep comparisons valid (see [ARCHITECTURE.md](ARCHITECTURE.md) sections 14 and 16):

- Run both stacks on the same hardware, PostgreSQL version/config, schema, indexes, and seed data.
- Disable debug logging, profiling, and in-app tracing during reported benchmark runs.
- Measure KPIs externally (`k6`, `docker stats`, `pg_stat_activity`, Redis `LLEN` / `INFO commandstats`, and post-run SQL consistency checks).
- Run each scenario at least 3 times and report median results.
