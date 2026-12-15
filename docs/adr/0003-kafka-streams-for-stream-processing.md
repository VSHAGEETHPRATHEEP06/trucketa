# 3. Kafka Streams for stream processing

- Date: 2026-12-11
- Status: Accepted

## Context

Tracking needs per-route state (latest position, progress, arrival state, ETA), event-time handling, and
recovery after a crash. Options: Kafka Streams, Apache Flink, or plain consumers with state in Redis/PostgreSQL.

## Decision

Kafka Streams, inside a Spring Boot application.

- It is a library, so there is no second cluster to run: scaling is "start another instance", up to the
  partition count of the input topic.
- State lives in local RocksDB stores backed by compacted changelog topics, so a replacement instance restores
  it from Kafka. Standby replicas (`num.standby.replicas`) keep a warm copy on another instance.
- Exactly-once read-process-write is built in (see ADR 0007).
- `TopologyTestDriver` runs the real topology in a unit test, with no broker.

## Consequences

- Flink would give richer windowing and savepoints, at the cost of operating a Flink cluster (or paying for a
  managed one). Nothing in TruckETA needs Flink-only features.
- Parallelism is capped by partition count, so topics are created with headroom (ADR 0004).
- Restores of large stores take time; measuring recovery after an instance is killed is a planned experiment.
