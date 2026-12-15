# 7. Delivery guarantees: at-least-once at the edge, exactly-once inside

- Date: 2026-12-11
- Status: Accepted

## Context

A fix travels device → ingest API → `gps-raw` → Kafka Streams → `route-positions` and later topics. Losing fixes
breaks ETAs; duplicates break counts and could trigger notifications twice.

## Decision

- **Device → ingest:** at-least-once. The API returns 202 only after Kafka has acknowledged every fix in the
  batch (`acks=all`). On any failure it returns 503 with `Retry-After`, and the device resends the whole batch.
  Fixes carry a device-generated `pingId`.
- **Ingest → `gps-raw`:** idempotent producer (`enable.idempotence=true`), so producer retries do not
  duplicate records. `max.block.ms` is 5 s, so an unreachable cluster gives a quick 503, not a hung request.
- **Inside Kafka Streams:** `processing.guarantee=exactly_once_v2`. Reading input, updating state stores and
  writing output commit in one Kafka transaction.
- **Duplicates from device resends** are dropped by `pingId` in the first step of the tracking topology, within
  10 minutes of receive time ([ADR 0013](0013-drop-device-resends-in-a-window-of-receive-time.md)).
- Downstream consumers read with `isolation.level=read_committed`.

## Consequences

- Exactly-once costs some latency (output is visible at each commit, every 100 ms by default) and needs a
  transaction log replicated to at least the configured minimum ISR. That is fine for this workload.
- The guarantee stops at Kafka. The notifier must deduplicate by event id itself before sending messages.

## Update, 2026-12-12

The notifier is built ([ADR 0018](0018-notifications-by-tolerance-and-rate-limit.md)). It runs with
`exactly_once_v2`, so a message to a customer and the state that says it was sent are committed together. Each
message has an id made of the route, the stop, the kind and the device time of the update behind it, so the same
update always gives the same id. tracking-api stores and pushes each id once. A real sender would use the id as
its idempotency key.
