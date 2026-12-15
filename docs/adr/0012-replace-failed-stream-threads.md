# 12. Replace failed stream threads, and report the Streams state in the health check

- Date: 2026-12-11
- Status: Accepted

## Context

In a local end-to-end run on an overloaded laptop, the Kafka broker kept missing its heartbeats and was
fenced. It aborted an open transaction, and the Streams thread failed to commit it
(`InvalidTxnStateException`). Kafka Streams' default response to a failed thread is to shut the whole client
down. The instance went on running, and `/actuator/health` went on reporting UP, but it processed nothing more:
the map stopped moving, and nothing would have restarted the instance.

## Decision

- An uncaught-exception handler (`ThreadRecovery`) **replaces the failed thread**. Under `exactly_once_v2` this
  is safe: the new thread aborts the open transaction and resumes from the last committed one, so no fix is lost
  or counted twice.
- A record that fails every time would kill each replacement too. After 10 replacements within 10 minutes
  (configurable), the handler shuts the client down instead.
- `/actuator/health` includes the **Kafka Streams state**: UP while running or rebalancing, DOWN otherwise. A
  client that has shut down is then visible, and ECS replaces the task.
- A record that cannot be deserialized is logged and skipped (`LogAndContinueExceptionHandler`). Failing on it
  would stop every route on its partition and use up the replacements in seconds.

## Consequences

- Transient broker trouble no longer needs a person to restart anything.
- A bug that fails on every record still stops the instance, now loudly and in a way the orchestrator acts on.
- Skipped records are only logged for now; a dead-letter topic would keep them for inspection.
- Locally, Docker Compose does not restart unhealthy containers; `docker compose ps` shows them as unhealthy.
- A test starts the real application context without a broker, so wiring mistakes in this setup (such as a
  circular dependency between the handler and the topology) fail the build.

## Update, 2026-12-13

The thread that keeps the global tables up to date (`segment-travel-times`, ADR 0015) cannot be replaced. Asked
to replace it, Kafka Streams 4.4.0 shuts the client down, as it should, but then throws a `ClassCastException`:
`KafkaStreams.replaceStreamThread` goes on to cast the global thread to a stream thread. An end-to-end run showed
this. tracking-streams ran on the host with local state from an earlier run, against a Kafka container created
afresh. The global table's saved offset lay past the end of the new, empty topic, so the global thread failed.
`ThreadRecovery` now asks for the shutdown at once when the global thread fails, and a test covers it. The
client still ends in ERROR, and the health check reports DOWN. Kafka Streams had already deleted the global
table's local copy, so a restart recovered.
