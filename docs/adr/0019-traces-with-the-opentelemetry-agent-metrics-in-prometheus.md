# 19. Traces across the Kafka hops with the OpenTelemetry agent, metrics in Prometheus, both in Grafana

- Date: 2026-12-13
- Status: Accepted

## Context

A fix travels through a chain of services joined by Kafka. It goes from the device to the ingest API, through
`gps-raw` to tracking-streams, through `route-progress` and `stop-events` to tracking-api, the history and the
notifier, and the notifier's messages go through `notifications` back to tracking-api. When the map lags or a
message is missing, the first question is where along that chain. Health checks and logs answer it one service at a
time.

The roadmap asked for traces across the Kafka hops and a Grafana dashboard. Three things had to be decided: how the
services are instrumented, what is measured, and how it runs on a laptop.

## Decision

**Traces from the OpenTelemetry Java agent, on every service.** The agent (2.34.0) is attached with `-javaagent`
and needs no code. It traces Spring MVC, HTTP clients, the Kafka producer and consumer, Kafka Streams, Spring Kafka
listeners and JDBC. It writes the trace context into a `traceparent` header on every Kafka record it sends, and
continues the trace where the record is consumed. A batch of fixes posted to the ingest API is one trace: its
records through `gps-raw` and tracking-streams, their positions and progress through `route-positions` and
`route-progress` to tracking-api and the notifier, stop changes through `stop-events`, and the notifier's messages
through `notifications` back to tracking-api. The history reads in batches, so each of its batch spans links to the
traces of the records in the batch, rather than sit inside one of them.

- **Sampling:** one trace in ten, decided where the trace starts (the simulator, or the ingest API for any other
  client) and followed by every service after it (`parentbased_traceidratio`). At demo rates every path still shows
  many times a minute. At the load test's 5,000 fixes a second, it is a tenth of the batches. Prometheus sends a
  trace context marked "not sampled" with each scrape, so the agent leaves the scrapes out. They were a third of
  all traces, and they put a "user" in front of every service on the service map.
- **Export:** OTLP over HTTP straight to Tempo. The agent exports neither metrics nor logs.
- **Tempo** keeps the traces on its local disk, and derives from them a service graph (which service feeds which,
  how often and how fast), which it writes to Prometheus for Grafana's service map. Go does not see a container's
  memory limit, so Tempo runs with `GOMEMLIMIT` (400 MiB of its 512 MB).

**No record cache on tracking-streams' position aggregate.** Kafka Streams keeps the updates of a DSL aggregate in
a record cache and forwards them when the cache is flushed, at the next commit. The flush runs outside the
processing of any fix, so the trace of each fix ended in tracking-streams, and every position and progress update
started a trace of its own: 476 of the 525 traces in the first minutes of the end-to-end run. The position store
now has no cache, so each position goes on while its fix is processed, and the fix's trace goes on with it. At one
fix a second per route, the cache rarely had two updates of the same route to merge within the 100 ms commit
interval. What it did merge were bursts of late fixes, which now go on one by one; tracking-api drops those that
are not newer than the progress it has. The topology tests already ran without the cache.

**Metrics from Micrometer, scraped by Prometheus.** Every service exposes `/actuator/prometheus`, with its name on
every series (`application`). Prometheus scrapes each one every 5 seconds on the port it publishes on the host, so
the same targets work for services in containers and on the host. The Kafka clients' and Kafka Streams' own metrics
come through Spring's Micrometer listeners: records processed, consumer lag, records dropped, the resends
tracking-streams drops (ADR 0013), the notifier's messages (ADR 0018). New meters:

| Meter | Service | What |
|---|---|---|
| `trucketa.ingest.fixes` | ingest-api | Fixes written to `gps-raw` and acknowledged by Kafka |
| `trucketa.live.updates` | tracking-api | Updates published to the live map, by kind: progress, stop changes, messages |
| `trucketa.live.subscribers` | tracking-api | Browsers connected to the live updates |
| `trucketa.live.latency` | tracking-api | Time from a fix to its progress being published to the map (below) |

**Latency from receipt, and from the device clock.** `trucketa.live.latency` times each progress update that
tracking-api publishes to the map from its fix, twice:

- **From receipt** (`since="received"`): from the ingest API receiving the fix. This is the pipeline: Kafka,
  tracking-streams, Kafka again, Redis. It needs the receive time on the progress, so `RoutePosition` and
  `RouteProgress` now carry the fix's `receivedTime`. The field is optional, so records written before it still
  read, and their progress is timed from the device clock only.
- **From the device clock** (`since="device"`): what a customer watching the map sees. It includes the time a
  device held its fixes without signal. The simulator's backlogs last minutes, so the tail of this one says how
  often trucks lose signal, not how fast the pipeline is.

The README's latency target was "device time to SSE push". A pipeline cannot be held to a target that includes the
devices' signal, so the target is now measured from receipt, with the device view next to it. Both have histogram
buckets from 50 ms to 5 minutes, so Prometheus can take percentiles across instances. "Published" is when
tracking-api publishes the update to Redis. The push to each browser follows through Redis pub/sub and is not
timed.

**Grafana, as code.** The data sources and the TruckETA dashboard are provisioned from `observability/grafana`, and
changes made in the UI are not kept. The dashboard has:

- fixes in and updates out;
- the two latencies, the ingest API's latency, and the notifier's messages;
- records processed, consumer lag, and records dropped on purpose;
- each service's state, heap and CPU;
- the service map, and the latest traces of fixes.

Tempo draws a span that starts a trace as called by a "user". The history's batch spans start traces, and so do
Docker's health checks, so the service map leaves that node out.

**On a laptop.** Prometheus, Tempo and Grafana start with the apps (`--profile apps`). With `--profile
observability` they start alone, for services run on the host. Their ports are bound to localhost, because Grafana
lets anyone in as admin, which is meant for local use only. Every image carries the agent and its settings
(`observability/otel-agent.properties`). For services run on the host, the build copies the same jar to
`target/otel/`.

## Alternatives considered

- **Spring Boot's own tracing** (Micrometer Observation with the OpenTelemetry bridge) covers Spring MVC,
  `KafkaTemplate` and `@KafkaListener`, but not Kafka Streams. Two of the five services are Kafka Streams apps, and
  they are the hops that matter most. Tracing them by hand would mean extracting and injecting the context around
  every processor.
- **Kafka Streams' processor wrapper** (`processor.wrapper.class`, Kafka 4.0) could put a span around every
  processor in one place. It is Kafka's own hook, but it is code to own and test, for what the agent already does.
- **Keeping the record cache** would leave the main path untraced past tracking-streams: one trace would show a fix
  going in, and others its position and progress coming out, with nothing to join them.
- **A sampler that leaves out the scrapes by their URL** is not a setting of the agent; it would be an extension
  jar to build and load. The header is one setting in Prometheus.
- **An OpenTelemetry Collector** between the services and the backends is where sampling, batching and routing
  belong in production. Locally it would be one more container with nothing to do.
- **Metrics through the agent** (OTLP) instead of Micrometer: the services' own meters and Kafka's are already in
  Micrometer, and one path for metrics is enough.
- **Grafana's all-in-one image** (`otel-lgtm`) is one container, but over a gigabyte, with Loki and Pyroscope that
  this project does not use. The Prometheus and Grafana images were already on the machine this was built on.
- **Jaeger** has its own UI. Tempo fits into Grafana: TraceQL, the service map, and the dashboard in one place.

## Consequences

- New: the `observability/` folder (Prometheus, Tempo and Grafana settings, the dashboard, the agent's settings),
  three services in Compose, the agent in every image, `receivedTime` on `RoutePosition` and `RouteProgress`, the
  meters above, and no record cache on the position store.
- The agent costs start-up time and memory. Measured on the laptop, each service started alone, two runs each:
  ingest-api took 4.4 s to start instead of 2.2 s, and tracking-streams 6.9 s instead of 3.8 s. After a full GC,
  heap and metaspace grew by 44 MB (from 71 MB) and 42 MB (from 103 MB), with about 4,700 more classes loaded.
- A sampled batch of fixes is a trace of 170 to 190 spans. For each fix, tracking-streams sends four changelog
  records and two output records, and the agent traces every send. Sampling keeps the volume in check.
- Redis calls do not show as spans of their own: the agent's Lettuce instrumentation did not apply to Lettuce 7.8,
  which Spring Boot 4.2 brings. Their time is inside tracking-api's span for each update.
- Tempo keeps the traces inside its container, so `docker compose down` deletes them. Prometheus keeps two days, in
  a Docker volume that only `docker compose down -v` deletes.
- Logs do not carry trace ids yet, so a log line cannot be followed to its trace.
- Nothing alerts: the dashboard shows the state, and nobody is paged.
- The latency target is measured in week 3, at load, on this dashboard.

## End-to-end run, 2026-12-13

Kafka, Schema Registry, Redis, PostgreSQL, Prometheus, Tempo and Grafana ran in Docker on the laptop. The five
services and the simulator ran on the host with the agent; halfway through, ingest-api was swapped for its
container image, which has the agent built in. 20 simulated trucks sent about 21 fixes a second.

- Every query on the dashboard returned data.
- With the position cache off, each of the 10 sampled traces of fixes checked spanned the simulator, ingest-api,
  tracking-streams, tracking-api and the notifier, in 132 to 192 spans, with no span missing its parent. In them,
  162 records went through `gps-raw` to tracking-streams, and 161 progress updates through `route-progress` to
  tracking-api and to the notifier.
- In one trace, tracking-api read a fix's progress about 140 ms after the simulator posted the fix. Most of that
  went to tracking-streams' sends, about 100 ms each: Kafka Streams batches its output for up to 100 ms
  (`linger.ms`) and commits every 100 ms under exactly-once, and readers see the records only after the commit.
- The history's batch spans have no parent, link to the records of their batch (17 in the ones checked), and hold
  the inserts.
- After Prometheus started sending its header, no scrape was traced.
- Over 12 minutes, 13:43 to 13:55 UTC, with ingest-api in its container: 14,730 fixes received (20.5 a second), and
  12,515 progress updates, 241 stop changes and 70 messages published. From receipt to published: p50 0.16 s, p95
  0.24 s, p99 0.31 s (Prometheus' estimates within the buckets); 98.8% within 250 ms, all within 1 s. From the
  device time: p50 0.17 s, p99 0.42 s. The ingest API answered in 19 ms at p50 and 84 ms at p99, and no consumer
  lag built up.
- While ingest-api was swapped for its container, the simulator held its fixes for about 20 seconds. The
  device-time p99 rose to 20 s for that minute; the latency from receipt did not.
- Memory over those minutes: Tempo 160 to 370 MB of its 512 MB, Prometheus 125 to 150 MB, Grafana about 180 MB, and
  ingest-api's container, with the agent, 380 to 415 MB of its 512 MB.
- A first attempt ran for hours while the laptop slept and woke. Tempo, then without `GOMEMLIMIT` and limited to
  384 MB, was killed for running out of memory.
