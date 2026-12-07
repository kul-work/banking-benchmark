# Laravel Rust vs. Spring Boot Java - vanilla perfomance benchmark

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

---

## Smoke Test Conclusion

Preliminary k6 smoke tests (60s warm-up at 2 VUs + 65s load stage up to 20 VUs) were executed locally on a single laptop for both stacks. These runs validate basic functionality and relative behavior before full-duration benchmarks on dedicated infrastructure.

### Test Environment (Local Laptop)

- **Infra**: Intel(R) i5 CPU, 16 GB RAM, OS Windows 11 
- **Runtimes & Tools**: `rustc 1.100.1`, Java `21`, `k6 v2.4.0`
- **Note**: App server, database, and `k6` all ran on the same machine.

### Results Summary

| Scenario | Stack | Requests | Throughput | Error rate | Avg | p50 (med) | p95 | Max | Report |
|---|---|---:|---:|---:|---:|---:|---:|---:|---|
| Baseline (`GET /api/version`) | Laravel Rust | 1,465,283 | 22,542.6 req/s | 0.00% | 0.69 ms | 0.64 ms | 1.54 ms | 68.78 ms | [HTML](reports/report.laravel-rust-baseline.html) |
| Baseline (`GET /api/version`) | Spring Boot | 722,214 | 11,110.9 req/s | 0.00% | 1.39 ms | 1.12 ms | 3.02 ms | 411.87 ms | [HTML](reports/report.spring-boot-baseline.html) |
| Read-heavy (`GET /tables`) | Laravel Rust | 252,679 | 3,887.2 req/s | 0.00% | 4.32 ms | 4.22 ms | 6.02 ms | 121.06 ms | [HTML](reports/report.laravel-rust-readheavy.html) |
| Read-heavy (`GET /tables`) | Spring Boot | 147,899 | 2,275.3 req/s | 0.00% | 7.23 ms | 6.66 ms | 12.24 ms | 224.87 ms | [HTML](reports/report.spring-boot-readheavy.html) |

### Takeaways

- **Baseline (`GET /api/version`)**: <span style="color:#D97706">Laravel Rust delivered ~2.03x higher throughput</span> (`22,542.6` vs. `11,110.9` req/s) with roughly half the p50/p95 latency (`0.64 ms` / `1.54 ms` vs. `1.12 ms` / `3.02 ms`) and much tighter tail max (`68.78 ms` vs. `411.87 ms`).
- **Read-heavy (`GET /tables`)**: <span style="color:#D97706">Laravel Rust delivered ~1.71x higher throughput</span> (`3,887.2` vs. `2,275.3` req/s) and roughly half the p95 latency (`6.02 ms` vs. `12.24 ms`).
- **Scope caveat**: <span style="color:#D97706">These are short local smoke tests</span> on a laptop (not isolated hardware or the 10–30 min steady-state runs in [ARCHITECTURE.md](ARCHITECTURE.md)), and the read-heavy script currently exercises `GET /tables` rather than the full `accounts`/`payments`/`ledger` endpoints.


## Status

WiP, overall about 12% of the specified system is implemented.
