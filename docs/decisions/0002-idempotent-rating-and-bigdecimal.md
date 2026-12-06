# ADR 0002: Database-Enforced Idempotency Keys and Integer Minor Units

## Context

Telecom mediation gateways and Kafka consumers deliver CDR events with at-least-once semantics. Rebalancing, network timeouts, or HTTP retries routinely replay the same CDR `eventId`. In addition, floating-point (`double`) arithmetic introduces rounding drift across millions of small roaming charges.

## Decision

1. **`event_id` is the primary key of `usage_records`.** A duplicate `eventId` is detected either on the initial lookup or via `DataIntegrityViolationException` under concurrent races, returning the original rated result with `duplicate: true` and incrementing `billing_duplicate_blocked_total`.
2. **All monetary balances and rates are stored in `long` minor units (kurus / cents).** Roaming multipliers use `BigDecimal` with explicit `RoundingMode.HALF_UP` to integer minor units.
3. **Optimistic locking (`@Version`) on `subscribers`** prevents lost updates when multiple concurrent events arrive for the same subscriber, backed by bounded retry (`MAX_OPTIMISTIC_RETRIES = 6`).

## Consequences

- Zero double-billing under concurrent retries or Kafka rebalances.
- Zero floating-point drift on subscriber ledgers.
- Known tradeoff: Under extreme hot-key contention on a single subscriber, optimistic retries add tail latency; Kafka partitioning by `subscriberId` serializes per-subscriber events in production so contention stays near zero.
