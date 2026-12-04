# Banking Benchmark

Testing Lavarel Rust vs. Spring Boot performance.

## Benchmark architecture

See ARCHITECTURE.md

## Running apps

### Lavarel Rust with Rust 1.99+

cd ./lavarel-rust

//Development
laravel dev

//Production
npm run build
cargo build --release
cargo run --release

### Spring Boot with Java 21

cd ./spring-boot
mvn clean install
mvn spring-boot:run

## RUN BENCHMARKS

k6 run ./common/k6/script.js --summary-export=reports/script.json
