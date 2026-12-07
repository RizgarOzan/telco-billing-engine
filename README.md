# telco-billing-engine

[![CI](https://github.com/RizgarOzan/telco-billing-engine/actions/workflows/ci.yml/badge.svg)](https://github.com/RizgarOzan/telco-billing-engine/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)
![Java 21](https://img.shields.io/badge/Java-21-ED8B00)
![Spring Boot 3.4](https://img.shields.io/badge/Spring%20Boot-3.4-6DB33F)

Event-driven telecom BSS usage metering, tiered tariff rating, and billing ledger service built with **Java 21**, **Spring Boot 3.4**, **Apache Kafka**, **PostgreSQL** (Flyway), **Redis**, **OpenTelemetry / Prometheus**, **Kubernetes (Helm)**, and **Azure Container Apps**.
**[Try the live interactive console in your browser](https://rizgarozan.github.io/telco-billing-engine/)** (zero install — runs the same tariff rating math, idempotency guard, Transactional Outbox queue, and DLT router client-side).

<p align="center"><a href="https://rizgarozan.github.io/telco-billing-engine/"><img src="docs/media/console.webp" width="900" alt="Live console after a burst of CDRs: 22 rated, 1 duplicate blocked by the idempotency key, 1 poison record routed to the DLT, and every rated CDR flowing through the Transactional Outbox to Kafka."></a></p>

## Problem it solves

Telecom mediation gateways emit Call Detail Records (CDRs) for voice, data, and SMS with at-least-once delivery. Naive rating services suffer from three production bugs:
1. **Double billing** when Kafka rebalances or HTTP clients retry the same CDR `eventId`.
2. **Dual-write drift** when a balance debit commits to PostgreSQL but the downstream Kafka publish fails (or vice versa).
3. **Poison-pill stalls** when a malformed or unknown-subscriber CDR blocks an entire Kafka partition.

`telco-billing-engine` solves all three with database-enforced idempotency keys (`usage_records.event_id`), optimistic locking (`@Version` with bounded retry), the **Transactional Outbox** pattern (`outbox_events` committed in the same SQL transaction as the debit), integer minor-unit / `BigDecimal` tariff math, and a dedicated Dead-Letter Topic (`cdr.usage.dlt`).

## Architecture

```
cdr.usage.raw (Kafka) ──▶ CdrKafkaConsumer ──(invalid/poison)──▶ cdr.usage.dlt
                                 │
POST /api/v1/usage ──────────────▼
                           SubscriberRateGuard (Redis ZSET / local sliding window)
                                 │
                                 ▼
                           BillingService (ACID Transaction)
                             ├─ Idempotency check (usage_records PK)
                             ├─ RatingEngine (pure Java 21, minor units + BigDecimal)
                             ├─ SubscriberAccount debit (@Version optimistic lock)
                             └─ OutboxEvent insert (same TX)
                                 │
                                 ▼
                           OutboxRelay ──▶ billing.rated.events (Kafka, key=subscriberId)
                                 │
                                 ▼
                           /actuator/prometheus + OpenTelemetry spans + /actuator/health/{liveness,readiness}
```

## Measured results

Verified locally via `mvn -B test` (Java 21.0.12 LTS, Spring Boot 3.4.2, EmbeddedKafka 3.8.1, Flyway + H2 PostgreSQL-compatibility mode, 14/14 JUnit 5 tests passing):

| Check | Measured |
|---|---|
| Test suite (`RatingEngineTest`, `BillingServiceIntegrationTest`, `KafkaOutboxIntegrationTest`, `RateLimitAndEdgeCasesTest`) | **14 / 14 passed** (0 failures, 0 errors) |
| Duplicate CDR blocking (REST + Kafka at-least-once redelivery) | **100% blocked** (zero double charges, `billing_duplicate_blocked_total` incremented) |
| Sliding-window burst rate limit & validation | Verified HTTP **429**, **404**, **400** and outbox retry exhaustion → `FAILED` |
| Concurrent hot-subscriber consistency (8 threads × 24 events on 1 account) | **Exact ledger match** via `@Version` optimistic retry |
| Single-node ACID rating + outbox throughput (500 sequential transactions, warmed) | **~397–426 ops/sec** (`p50: 2.1–2.2 ms`, `p95: 4.2–4.4 ms`, `p99: 6.2–6.3 ms`) |
| Poison CDR isolation | Routed to `cdr.usage.dlt` with topic/partition/offset/reason metadata |

## Run locally

Tests (zero external infrastructure needed — uses Flyway + H2 PG mode + EmbeddedKafka):

```bash
mvn -B test
```

Full stack with PostgreSQL 16, Apache Kafka (KRaft), Redis 7, and Prometheus:

```bash
docker compose up --build
```

Kubernetes, Helm & Azure Container Apps deployment:

```bash
kubectl apply -f deploy/k8s/deployment.yaml
helm install telco-billing deploy/helm/telco-billing
```

- Kubernetes manifests ([deploy/k8s/deployment.yaml](deploy/k8s/deployment.yaml)) & parameterized Helm chart ([deploy/helm/telco-billing/](deploy/helm/telco-billing/)): non-root `securityContext`, read-only root filesystem, `startupProbe` / `livenessProbe` / `readinessProbe`, `HorizontalPodAutoscaler`, `PodDisruptionBudget`, and Prometheus `ServiceMonitor` (validated with `helm lint` and `helm template` in CI).
- Azure Container Apps IaC ([deploy/azure/containerapp.bicep](deploy/azure/containerapp.bicep)): Log Analytics workspace, system-assigned managed identity, HTTP concurrency scaling, and health probes.

## Engineering notes & known limits

- [ADR 0001 — Transactional Outbox over dual-write](docs/decisions/0001-transactional-outbox.md)
- [ADR 0002 — Database-enforced idempotency and minor-unit arithmetic](docs/decisions/0002-idempotent-rating-and-bigdecimal.md)
- [Architecture & tradeoff FAQ](docs/architecture-notes.md)
- **Turkish locale note (`tr_TR`):** Kafka 3.8.1's `KafkaConfig` calls `"classic".toUpperCase()` without `Locale.ROOT`, throwing `No enum constant GroupType.CLASSİC` on Turkish Windows JVMs. `pom.xml` sets `-Duser.language=en -Duser.country=US` in Surefire so tests remain portable across locales.
- **Known limits:** The benchmark runs against embedded H2 in PostgreSQL mode rather than a networked PostgreSQL + multi-broker Kafka cluster; `OutboxRelay` uses scheduled polling rather than Debezium WAL CDC; tariff plans are static in code rather than loaded from a versioned tariff catalog table.

## License

MIT — see [LICENSE](LICENSE).
