# ADR 0001: Transactional Outbox over Direct Dual-Write to Kafka

## Context

When a telecom CDR event is rated, two state changes must happen:
1. The subscriber's balance/bundle quota and `usage_records` row are committed in PostgreSQL.
2. A `USAGE_RATED` event is published to Kafka (`billing.rated.events`) for downstream invoicing, analytics, and real-time balance alerts.

Publishing to Kafka directly inside the JPA transaction creates a dual-write hazard: if the process crashes after Kafka acknowledges the message but before PostgreSQL commits (or after PostgreSQL commits but before Kafka acknowledges), the ledger and downstream consumers silently diverge.

## Decision

Write every `USAGE_RATED` event into an `outbox_events` table inside the same ACID database transaction as the subscriber debit and `usage_records` insert. `OutboxRelay` polls pending rows in creation order, publishes each payload to Kafka keyed by `subscriberId` (`aggregate_id`), and marks the row `PUBLISHED`.

## Consequences

- **Zero lost events and zero phantom charges** on broker outages or worker crashes.
- **At-least-once delivery** to downstream Kafka consumers (consumers deduplicate by `eventId`).
- **Known tradeoff:** Polling introduces sub-second relay latency (`poll-interval-ms: 1000`). At higher throughput, the same table schema supports Debezium CDC log-tailing without changing the service code.
