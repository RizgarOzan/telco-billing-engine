# Interview Defense Guide — telco-billing-engine

1. **Why Transactional Outbox instead of Kafka transactions?**
   Kafka transactions only coordinate Kafka topics (produce + offset commit); they cannot participate in a PostgreSQL transaction without 2PC/XA. Writing to `outbox_events` in the same SQL transaction guarantees atomicity between the subscriber ledger and the emitted event.
2. **What happens if the same CDR arrives twice concurrently on two threads?**
   Both threads may pass the initial `findById(eventId)` check, but `event_id` is the PRIMARY KEY of `usage_records`. One transaction commits; the second hits `DataIntegrityViolationException`, rolls back cleanly, reads the committed record, increments `billing_duplicate_blocked_total`, and returns `duplicate=true`.
3. **Why partition Kafka topics by `subscriberId`?**
   So all usage events for one subscriber land on the same partition and are processed in order, avoiding optimistic-lock retries on `subscribers.version` and keeping bundle exhaustion deterministic.
4. **Why store money in `long` minor units instead of `double` or `BigDecimal` columns?**
   `double` cannot represent `0.1` cleanly in binary and drifts over thousands of charges. `long` minor units give exact integer arithmetic and compact indexes; `BigDecimal` with `HALF_UP` is used only when multiplying by fractional roaming multipliers.
5. **How does the Dead-Letter Topic (DLT) work?**
   If `CdrKafkaConsumer` receives malformed JSON, missing fields, non-positive quantity, or an unknown subscriber, it catches the failure, wraps the original topic/partition/offset/reason/payload in a JSON envelope, publishes it to `cdr.usage.dlt`, and increments `billing_dlt_routed_total` so poison messages never block the consumer partition.
6. **How do Kubernetes probes and graceful shutdown protect in-flight billing?**
   `server.shutdown=graceful` with a 20s timeout lets active HTTP/JPA transactions drain on `SIGTERM`. `startupProbe` gives the JVM time to boot, `readinessProbe` stops traffic if the DB/app is unhealthy, and `PodDisruptionBudget (minAvailable: 1)` preserves availability during node upgrades.
7. **How does the Redis rate guard degrade if Redis goes down?**
   `SubscriberRateGuard` uses a Redis ZSET sliding window when `billing.rate-limit.use-redis=true`, with a 500ms timeout and automatic fallback to a synchronized per-subscriber in-memory window so a cache outage does not halt billing ingestion.
8. **How would you scale this to 100k CDRs/sec?**
   Replace polling `OutboxRelay` with Debezium CDC on PostgreSQL WAL, shard `usage_records` by month/tenant, increase Kafka partition count keyed by `subscriberId`, and horizontally autoscale stateless pods via HPA (KEDA scaled on Kafka consumer lag).
