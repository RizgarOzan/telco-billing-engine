# Architecture & Tradeoff Notes — telco-billing-engine

Design rationale and frequently asked engineering questions on CDR rating, idempotency, and outbox delivery.

1. **Why Transactional Outbox instead of Kafka transactions?**
   Kafka transactions coordinate Kafka topics (produce + consumer offset commit) and cannot join a PostgreSQL transaction without distributed 2PC/XA. Inserting into `outbox_events` inside the same local SQL transaction as the subscriber balance debit guarantees atomicity between ledger state and downstream event emission.

2. **What happens if the same CDR arrives concurrently on two threads?**
   Both threads may pass an optimistic `findById(eventId)` read, but `event_id` is the `PRIMARY KEY` of `usage_records`. One transaction commits; the racing transaction catches `DataIntegrityViolationException`, rolls back cleanly, reads the committed charge, increments `billing_duplicate_blocked_total`, and returns `duplicate=true` with zero double-charging.

3. **Why partition Kafka topics by `subscriberId`?**
   Routing all CDRs for a given subscriber to the same partition preserves per-subscriber ordering, minimizes optimistic-lock contention on `subscribers.version`, and keeps allowance/bundle depletion deterministic.

4. **Why store balances and charges in `long` minor units instead of `double`?**
   IEEE-754 binary floating point cannot represent base-10 decimals such as `0.1` exactly, accumulating rounding drift across millions of CDRs. `long` minor units provide exact integer ledger arithmetic and compact indexes; `BigDecimal` (`HALF_UP`) is used only when applying fractional roaming multipliers.

5. **How does Dead-Letter Topic (`cdr.usage.dlt`) isolation work?**
   When `CdrKafkaConsumer` encounters malformed JSON, missing fields, non-positive usage quantities, or an unknown subscriber, it wraps the original topic, partition, offset, failure reason, and raw payload into a diagnostic envelope on `cdr.usage.dlt` and increments `billing_dlt_routed_total`, keeping the partition moving.

6. **How do Kubernetes probes and graceful shutdown protect in-flight transactions?**
   `server.shutdown=graceful` (20s drain window) allows active HTTP and JPA transactions to complete on `SIGTERM`. `startupProbe` accommodates JVM cold start, `readinessProbe` removes unhealthy pods from service endpoints, and `PodDisruptionBudget (minAvailable: 1)` prevents full-service eviction during node maintenance.

7. **How does `SubscriberRateGuard` behave if Redis is unreachable?**
   When `billing.rate-limit.use-redis=true`, `SubscriberRateGuard` executes a Redis ZSET sliding window with a 500ms timeout and falls back automatically to a per-subscriber in-memory window so a cache outage degrades rate-limit coordination rather than halting CDR rating.

8. **What changes at 100k+ CDRs/sec?**
   Replace scheduled `OutboxRelay` polling with Debezium WAL CDC on PostgreSQL, range-partition `usage_records` by billing period, scale Kafka partitions keyed by `subscriberId`, and autoscale stateless pods on consumer lag via KEDA/HPA.
