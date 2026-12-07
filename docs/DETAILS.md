# Details

The long-form documentation, moved out of the README so the front page stays short. [Back to README](../README.md)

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

## Engineering notes & known limits

- [ADR 0001 — Transactional Outbox over dual-write](decisions/0001-transactional-outbox.md)
- [ADR 0002 — Database-enforced idempotency and minor-unit arithmetic](decisions/0002-idempotent-rating-and-bigdecimal.md)
- [Architecture & tradeoff FAQ](architecture-notes.md)
- **Turkish locale note (`tr_TR`):** Kafka 3.8.1's `KafkaConfig` calls `"classic".toUpperCase()` without `Locale.ROOT`, throwing `No enum constant GroupType.CLASSİC` on Turkish Windows JVMs. `pom.xml` sets `-Duser.language=en -Duser.country=US` in Surefire so tests remain portable across locales.
- **Known limits:** The benchmark runs against embedded H2 in PostgreSQL mode rather than a networked PostgreSQL + multi-broker Kafka cluster; `OutboxRelay` uses scheduled polling rather than Debezium WAL CDC; tariff plans are static in code rather than loaded from a versioned tariff catalog table.
