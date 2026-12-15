# TruckETA

**Honest delivery ETAs and proof of arrival, built on Kafka Streams.**

[![CI](https://github.com/VSHAGEETHPRATHEEP06/trucketa/actions/workflows/ci.yml/badge.svg)](https://github.com/VSHAGEETHPRATHEEP06/trucketa/actions/workflows/ci.yml)
![Java 25](https://img.shields.io/badge/Java-25-blue)
![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6db33f)
![Kafka 4.4](https://img.shields.io/badge/Kafka-4.4-231f20)

> **Status: in progress.** Week 1 is done: simulated trucks → ingest API → Kafka → Kafka Streams (position by
> event time, progress along the planned route, a naive ETA per stop) → Redis → a live map over Server-Sent
> Events. Week 2 is done too: arrivals are confirmed from evidence and measured against naive geofences, a fix
> that a device sends twice is counted once, every fix and stop change is kept for 14 days in PostgreSQL/PostGIS,
> and a nightly job turns that history into travel times per map tile and hour, and into how much longer stops
> take than planned. ETAs from them have about a quarter of the naive ETA's median error on simulated trips, and
> are no longer late on average for stops far ahead. Each comes with a 90% delivery window, calibrated on the
> ETAs of the last week, that held 89.6% of arrivals over eight simulated test weeks, and 89% to 90% at every
> horizon. A notifier tells each stop's customer the window, a new one only when the old one no longer holds the
> truck, and the arrival, each once. Each service is traced with the OpenTelemetry agent, so a batch of fixes can
> be followed across every Kafka hop to the map, and a Grafana dashboard shows the pipeline. Week 3 has started:
> a Gatling load test of simulated devices found the first limit on a laptop, tracking-api's Redis writes. With
> one Redis call per batch instead of four per update, 99.8% of updates now reach the map within 0.5 s at 1,000
> fixes a second. After a tracking-streams instance was killed under load, the lag was back to normal in 12 s.
> The Terraform for AWS is written and checked in CI, but not applied yet (ADR 0022); the deployment, and the load
> test there up to 5,000 fixes a second, come next. See the [roadmap](#roadmap). Numbers are published only once they are measured.

## The problem

Delivery apps show customers a truck on a map and a delivery window. Two things make people stop trusting them:
windows that keep moving, and "Arrived" alerts when no truck is there. Both are stream-processing problems.
GPS is noisy and arrives late and out of order, and ETAs are shown without honest uncertainty.

## What TruckETA does

- Ingests GPS from thousands of trucks and tracks each one by the **device's clock**, not by when the data
  happened to arrive. A late backlog never drags a truck backwards.
- Learns from its own history how long trucks take to cross each part of the city at each hour, and predicts
  ETAs from it. On simulated trips: a median error of 1.2 minutes, against 4.8 for distance over current speed.
- Predicts a **calibrated** delivery window for each stop: a 90% window should contain the real arrival about
  90% of the time. On simulated trips it held 89.6% of arrivals, and 89.2% of those more than 30 minutes ahead,
  where a fixed ±15 minutes held 58.4%.
- Confirms an arrival only with **evidence**: inside the geofence, speed near zero, and stopped long enough. On
  simulated trips that means 0.3 false "arrived" alerts per 100 stops, against 263 for a naive geofence.
- Tells the customer of each stop only what matters: the window once the truck is on its way, a new one only
  when the current window reaches more than 5 minutes past the one told (at most every 5 minutes), and the
  arrival. On simulated trips: 1.5 window messages per stop, against 79 for every new window, and the truck came
  more than 5 minutes outside the last window told at 1.9% of stops. Told only the first window, 62.7% of the
  stops after a hold-up were more than 5 minutes out. Each message is shown once, however often Kafka delivers
  it.

## Architecture

```mermaid
flowchart LR
    sim["fleet-simulator"]:::built --> ing["ingest-api"]:::built --> raw[("gps-raw")]:::built
    ing --> plans[("route-plans")]:::built
    raw --> ts["tracking-streams"]:::built
    plans --> ts --> prog[("route-progress")]:::built --> api["tracking-api<br/>Redis + SSE + map"]:::built
    ts --> stops[("stop-events")]:::built --> api
    plans --> api
    raw --> hs["history"]:::built --> pg[("PostgreSQL<br/>+ PostGIS")]:::built
    stops --> hs
    prog --> hs
    pg --> tt["travel-times<br/>nightly job"]:::built --> stt[("segment-travel-times")]:::built --> ts
    prog --> nt["notifier"]:::built --> nf[("notifications")]:::built --> api
    stops --> nt
    classDef built fill:#d8f3dc,stroke:#2d6a4f,color:#1b4332
```

Everything shown is built and tested. The full design, the topics, the arrival state machine and the delivery
guarantees are in [docs/architecture.md](docs/architecture.md).

## What works today

| Module | What it does |
|---|---|
| [`contracts`](contracts) | Avro schemas (`GpsPing`, `RoutePlan`, `RoutePosition`, `RouteProgress`, `StopEvent`, `SegmentTravelTimes`, `Notification`), generated classes, Schema Registry with BACKWARD compatibility |
| [`fleet-model`](fleet-model) | Simulated trucks and GPS devices, and the ground truth of where each truck really stopped. Trucks drive from a depot through their stops and back, stop at red lights, park up to 35 m from the stop, and sometimes swap two stops; some stops lie beside the road to an earlier one. Devices add noise and jumps, lose signal (also while parked), and upload the backlog after the live fix, so data arrives out of order. Now and then a device misses the acknowledgement of an upload and sends it again. Traffic is slower near the city centre, and slower still in weekday rush hours |
| [`travel-model`](travel-model) | The travel-time model, as a plain library: map tiles, hour buckets, tile traversals cut from a route's fixes, pace histograms, and paces per tile and hour with fallbacks to the tile over all hours and to the whole city. Also the delivery windows: split conformal prediction, per bin of how far ahead an ETA puts its stop |
| [`fleet-simulator`](fleet-simulator) | Runs a fleet of those trucks in real time: sends each trip's plan before its first fix, then the fixes, in batches, to the ingest API |
| [`ingest-api`](ingest-api) | `POST /v1/pings` on virtual threads: validates batches of up to 500 fixes, rejects device clocks more than 2 min ahead, writes to `gps-raw` keyed by route. `POST /v1/route-plans` writes plans to `route-plans`. 202 only after Kafka acknowledges every record (`acks=all`, idempotent producer); 503 with `Retry-After` otherwise |
| [`tracking-streams`](tracking-streams) | Kafka Streams with `exactly_once_v2`. Device time is the record time. First drops fixes a device sent twice: same truck, `pingId` and device time, received within 10 minutes (a RocksDB window store). Keeps the latest position per route (late fixes are counted, never applied backwards), joins it with the route's plan, snaps it onto the planned path without ever moving backwards, flags the truck off route beyond 150 m, and gives each remaining stop two ETAs: a naive one, and one from travel-time history (read as a `GlobalKTable`), scaled by how fast this truck has been against it, with each planned dwell stretched by how much longer stops have really taken. Once the nightly job has calibrated them, the history ETA comes with a 90% delivery window. Carries progress on from a later stop when a driver changes the order. Confirms an arrival only after the truck has stopped at the stop for 60 s (120 s for a stop out of sequence), in device-time order even when a backlog arrives late. Writes `route-positions`, `route-progress` (both compacted) and every stop's state changes to `stop-events` |
| [`notification-model`](notification-model) | What the customer of each stop is told, and when, as plain rules: the first window once the truck is on its way, a new window only when the current one reaches more than the tolerance outside the one told, no sooner than the minimum interval after it, and the arrival once it is confirmed. Every message has an id derived from the update behind it |
| [`notifier`](notifier) | Kafka Streams with `exactly_once_v2`: runs those rules on `route-progress` and `stop-events`, with what each stop's customer has been told in a state store per route, and writes `notifications`. A first start begins at the last 15 minutes of each topic, so a new deployment does not tell old news again |
| [`streams-support`](streams-support) | What both Streams apps share: Avro serdes, a health check that reports the Streams state, and the replacement of failed stream threads |
| [`tracking-api`](tracking-api) | Copies plans, progress, stop states and messages to customers into Redis, serves `GET /v1/routes` and `GET /v1/routes/{id}/notifications`, and pushes every update as Server-Sent Events (`/v1/stream`, `/v1/routes/{id}/stream`), fanned out across instances through Redis pub/sub. Stores and pushes each message to a customer once, by its id. Serves the live map at `/`, which marks each stop as approaching, truck at the stop, or visited, and gives each truck's next stop its ETA, in its delivery window once there is one, with what that stop's customer was told |
| [`history`](history) | Copies every fix from `gps-raw` and every stop change from `stop-events` into PostgreSQL/PostGIS, one poll's batch per transaction. Primary keys and `ON CONFLICT DO NOTHING` keep each fix and stop change once, however often Kafka delivers it. Fixes go into one partition per UTC day of device time, and days older than 14 days are dropped every hour. Also keeps the ETAs in `route-progress`, those of the first update of each minute per route, to calibrate the delivery windows on and to score them against. If the database is down, it retries until the batch is stored |
| [`travel-times`](travel-times) | The nightly job. Rolls up each day of fixes not yet rolled up into a pace histogram per tile and hour, in its own schema, so four weeks are kept although the fixes are dropped after two. Also sums how long each day's stops took against their planned dwells. Builds the model from the last 28 days. Calibrates the delivery windows on the ETAs of the last 7 days against the arrivals they were for, and logs how the windows shown then did. Publishes it all to `segment-travel-times` in one Kafka transaction. Runs once and exits; a second run rolls up nothing twice |

Tests: plain unit tests, the real topologies in `TopologyTestDriver` (simulated trips whose devices resend uploads
must give exactly the output of the same trips without the copies; the notifier tells each message once and
forgets quiet routes), ArchUnit rules that keep tracking logic free
of Kafka and Spring types, and Testcontainers integration tests: HTTP to a real Kafka broker, the tracking API
against a real Redis, from a stored update to an SSE event received over HTTP, the history service against
PostGIS (the migration, daily partitions, retention, each fix stored once, an ETA snapshot a minute), and the
travel-time job against PostGIS and Kafka (rollups, reruns, late uploads, a build in one transaction, windows
calibrated on stored ETAs). Seeded evaluations score arrival detection against naive geofences on 300 simulated
trips with known true visits, ETAs on a week of simulated trips after four weeks of simulated history,
delivery windows over eight pairs of weeks, each calibrated on one week and tested on the next, and ten ways of
telling customers on four weeks of trips, a fifth of them held up on the way.

Observability: every service runs with the OpenTelemetry Java agent, so a sampled batch of fixes is one trace
across every Kafka hop, from the simulator's POST to the map. Prometheus scrapes each service's metrics, and a
Grafana dashboard, provisioned from `observability/`, shows fixes in and updates out, the time from a fix to the
map, Kafka lag, each service's health, the service map and the latest traces (ADR 0019). Below, from the
end-to-end run in that ADR: the dashboard over 12 minutes with 20 simulated trucks, and one batch of fixes as a
trace. Most of the trace's time is tracking-streams' sends, which Kafka Streams batches for up to 100 ms.

![The TruckETA dashboard in Grafana over 12 minutes of the end-to-end run with 20 simulated trucks](docs/images/grafana-dashboard.png)

![A sampled batch of fixes as one trace in Tempo, from the simulator's POST through ingest-api and tracking-streams to tracking-api and the notifier](docs/images/fix-trace.png)

## Run it locally

You need Java 25 and Docker. Everything in containers, simulator included:

```bash
./mvnw -B -ntp -DskipTests package
docker compose --profile apps up -d --build --wait
open http://localhost:8087           # the live map
open http://localhost:3001           # Grafana: the TruckETA dashboard, the traces and the service map
```

The whole stack uses more than 2 GB of memory in Docker's VM, and Prometheus, Tempo and Grafana add about 0.6 GB
more. If Docker is already running other projects, or the machine has 8 GB of RAM or less, run the services on the
host instead, with the infrastructure alone in Docker:

```bash
# Kafka (KRaft), Schema Registry, Redis, PostgreSQL, and the topics; Prometheus, Tempo and Grafana
docker compose --profile db --profile observability up -d --wait

export OTEL_JAVAAGENT_CONFIGURATION_FILE=observability/otel-agent.properties   # the agent's settings (ADR 0019)
AGENT=-javaagent:target/otel/opentelemetry-javaagent.jar                       # the build copies the agent here
java $AGENT -jar ingest-api/target/trucketa-ingest-api-0.1.0-SNAPSHOT.jar               # http://localhost:8085
java $AGENT -jar tracking-streams/target/trucketa-tracking-streams-0.1.0-SNAPSHOT.jar   # health on :8086
java $AGENT -jar notifier/target/trucketa-notifier-0.1.0-SNAPSHOT.jar                   # health on :8089
java $AGENT -jar tracking-api/target/trucketa-tracking-api-0.1.0-SNAPSHOT.jar           # map on http://localhost:8087
java $AGENT -jar history/target/trucketa-history-0.1.0-SNAPSHOT.jar                     # health on :8088
java $AGENT -jar fleet-simulator/target/trucketa-fleet-simulator-0.1.0-SNAPSHOT.jar --trucketa.simulator.trucks=20
open http://localhost:3001                                                     # Grafana
```

Without `--profile observability` and `$AGENT`, everything runs the same, untraced.

Kafka keeps its topics only until `docker compose down`, but the Streams apps on the host keep their local state
in the temp folder. After recreating Kafka, delete that state before starting them again, or tracking-streams
starts once with its health DOWN (a restart then recovers):

```bash
rm -rf "${TMPDIR:-/tmp}"/kafka-streams/trucketa-*
```

The history is optional: without `--profile db` and the history service, everything else runs the same. So is
the travel-time job below; without it, the ETAs are the naive ones only. Without windows, the notifier tells
customers only the arrivals.
PostGIS publishes amd64 images only, so on Apple Silicon PostgreSQL runs under emulation; that is slower, but
enough for this (ADR 0014).

For a quicker demo, add `--trucketa.simulator.speed-kmh=100 --trucketa.simulator.stop-radius-km=1.5
--trucketa.simulator.stops-per-route=4 --trucketa.simulator.dwell=PT90S` to the simulator. The first arrivals
show within a few minutes, and whole routes finish in about a quarter of an hour. An arrival needs the truck to
stand at the stop for 60 s, so keep `dwell` well above that. `--trucketa.simulator.hazards=false` turns off red
lights, swapped stops and the other route hazards; GPS noise and signal loss have their own settings.

Build travel times from the history and publish them. That is the nightly job, run by hand; it exits when it is
done. Normally it uses the 28 days before today. For a demo, let it use today's fixes too, after the simulator has
run for a few minutes, and the map shows ETAs from travel-time history from then on:

```bash
TRAVEL_TIMES_INCLUDE_TODAY=true docker compose --profile apps run --rm --build travel-times
# or, with the services on the host
java -jar travel-times/target/trucketa-travel-times-0.1.0-SNAPSHOT.jar --trucketa.travel-times.include-today=true
```

Delivery windows are calibrated on history ETAs made before their stop was reached, and need at least 200 of
them. Run the job again once trucks have reached a few stops with those ETAs; it logs how many it had. With 20
simulated trucks, 10 minutes after the first run was enough. From then on, the map gives the next stop's window.

Read the state and the live updates:

```bash
curl -s localhost:8087/v1/routes             # every active route: plan, latest progress, stop states, messages
curl -s localhost:8087/v1/routes/<id>/notifications   # what each stop's customer was told
curl -sN localhost:8087/v1/stream            # Server-Sent Events: progress, stop and notification updates
```

Watch the topics:

```bash
docker compose --profile tools up -d --wait   # Kafka UI at http://localhost:8090

# or, in the terminal
docker compose exec schema-registry kafka-avro-console-consumer \
  --bootstrap-server kafka:19092 --topic route-progress --from-beginning \
  --formatter-property schema.registry.url=http://localhost:8081 \
  --formatter-property print.key=true \
  --formatter-property key.deserializer=org.apache.kafka.common.serialization.StringDeserializer
```

Query the history:

```bash
docker compose exec postgres psql -U trucketa -c "SELECT route_id, count(*) AS fixes,
  round(ST_Length(ST_MakeLine(position::geometry ORDER BY device_time)::geography)) AS metres
  FROM fix GROUP BY route_id ORDER BY route_id"
```

Send a fix by hand:

```bash
curl -i localhost:8085/v1/pings -H 'Content-Type: application/json' -d '{"pings":[{
  "pingId":"demo-1","routeId":"R-DEMO","truckId":"T-DEMO",
  "deviceTime":"'"$(date -u +%Y-%m-%dT%H:%M:%SZ)"'","lat":6.9271,"lon":79.8612,"speedMps":9.5}]}'
```

Load test: Gatling drives simulated trucks against the ingest API ([ADR 0020](docs/adr/0020-load-test-with-simulated-devices-and-a-shorter-session-timeout.md)). Each truck
records a fix every second and uploads every 5 s, so 1,000 trucks send about 1,000 fixes a second. With the
stack running and the simulator stopped:

```bash
./mvnw -B -ntp -pl load-test -am -DskipTests install   # once, and again after changing fleet-model
./mvnw -B -ntp -pl load-test gatling:test -Dtrucks=300 -Dramp=PT1M -Dhold=PT5M
```

The other settings are `-DuploadEvery` (`PT5S`), `-DingestUrl` (`http://localhost:8085`) and `-Dseed` (random
unless given; the run prints it). The report goes to `load-test/target/gatling/`, and the run fails if more
than 1% of requests fail. On a laptop, the platform keeps up with 1,000 trucks; with 2,000, the laptop itself runs
out ([ADR 0021](docs/adr/0021-progress-to-redis-in-one-script-call-per-batch.md)).

Run the tests with `./mvnw verify`. The integration tests start their own Kafka, Redis and PostGIS containers.

Stop everything with `docker compose --profile apps down`; add `-v` to delete the history as well.

## Repository layout

```text
contracts/           Avro schemas -> generated Java classes
ingest-api/          HTTP -> gps-raw, route-plans
tracking-streams/    Kafka Streams topology; domain/ holds the pure tracking and ETA rules
notification-model/  what each stop's customer is told, and when, as plain rules
notifier/            Kafka Streams: route-progress, stop-events -> notifications
streams-support/     Avro serdes, health check and thread replacement shared by the Streams apps
tracking-api/        Redis, REST, Server-Sent Events; static/ holds the map page
history/             Kafka -> PostgreSQL/PostGIS; db/migration/ holds the schema
travel-model/        tiles, hour buckets, traversals, pace histograms, the travel-time model, delivery windows
travel-times/        nightly job: fix and ETA history -> travel times and windows -> segment-travel-times
fleet-model/         simulated trucks, GPS devices and route hazards; the ground truth for tests
fleet-simulator/     runs simulated trucks in real time against the ingest API
load-test/           Gatling: simulated trucks against the ingest API, a check on every request
observability/       Prometheus, Tempo and Grafana settings, the dashboard, and the OpenTelemetry agent's settings
docs/architecture.md design, topics, guarantees, local vs AWS
docs/adr/            architecture decision records
docker-compose.yml   local infrastructure, topics, the services (profile apps), and the nightly job (profile jobs)
deploy/              the topics script, run locally and in AWS; aws/ holds the Terraform and its scripts (ADR 0022)
Dockerfile           one runtime image per service
```

## Decisions

| # | Decision | Status |
|---|---|---|
| [0001](docs/adr/0001-record-architecture-decisions.md) | Record architecture decisions | Accepted |
| [0002](docs/adr/0002-java-25-and-spring-boot-4.md) | Java 25 and Spring Boot 4.2 | Accepted |
| [0003](docs/adr/0003-kafka-streams-for-stream-processing.md) | Kafka Streams for stream processing | Accepted |
| [0004](docs/adr/0004-key-every-topic-by-route-id.md) | Key every tracking topic by routeId | Accepted |
| [0005](docs/adr/0005-event-time-from-the-device-clock.md) | Event time from the device clock; late fixes never move a truck backwards | Accepted |
| [0006](docs/adr/0006-avro-with-schema-registry.md) | Avro with Schema Registry, BACKWARD compatibility | Accepted |
| [0007](docs/adr/0007-delivery-guarantees.md) | At-least-once at the edge, exactly-once inside | Accepted |
| [0008](docs/adr/0008-topics-created-outside-the-applications.md) | Topics are created outside the applications | Accepted |
| [0009](docs/adr/0009-arrival-as-a-dwell-based-state-machine.md) | Arrival detection as a dwell-based state machine | Accepted |
| [0010](docs/adr/0010-calibrated-delivery-windows.md) | Calibrated delivery windows with split conformal prediction | Accepted |
| [0011](docs/adr/0011-redis-and-server-sent-events-for-the-live-map.md) | Redis and Server-Sent Events for the live map | Accepted |
| [0012](docs/adr/0012-replace-failed-stream-threads.md) | Replace failed stream threads; report the Streams state in the health check | Accepted |
| [0013](docs/adr/0013-drop-device-resends-in-a-window-of-receive-time.md) | Drop device resends by `pingId`, in a window of receive time | Accepted |
| [0014](docs/adr/0014-fix-history-in-postgresql-with-postgis.md) | Fix and stop-event history in PostgreSQL/PostGIS, daily partitions | Accepted |
| [0015](docs/adr/0015-travel-times-per-map-tile-and-hour.md) | Travel times per map tile and hour, built nightly and read as a global table | Accepted |
| [0016](docs/adr/0016-why-etas-ran-late-far-ahead.md) | Why ETAs ran late far ahead: the measurement, time at stops, and stops out of order | Accepted |
| [0017](docs/adr/0017-delivery-windows-by-split-conformal-prediction.md) | Delivery windows by split conformal prediction, per horizon, on the ETAs really shown | Accepted |
| [0018](docs/adr/0018-notifications-by-tolerance-and-rate-limit.md) | Notifications: a new window only when the old one no longer holds, at most every 5 minutes | Accepted |
| [0019](docs/adr/0019-traces-with-the-opentelemetry-agent-metrics-in-prometheus.md) | Traces across the Kafka hops with the OpenTelemetry agent, metrics in Prometheus, both in Grafana | Accepted |
| [0020](docs/adr/0020-load-test-with-simulated-devices-and-a-shorter-session-timeout.md) | A load test that drives simulated devices; tracking-streams gives up on a silent instance after 10 s | Accepted |
| [0021](docs/adr/0021-progress-to-redis-in-one-script-call-per-batch.md) | tracking-api sends a poll's progress to Redis in one script call | Accepted |
| [0022](docs/adr/0022-deploy-to-aws-with-terraform.md) | Deploy to AWS with Terraform: ECS Fargate, MSK with Standard brokers, ElastiCache and RDS | Proposed |

## Numbers

| Metric | Target | Measured |
|---|---|---|
| p99 latency, fix received to published on the live map | under 2 s at 5,000 fixes/s | **0.45 s at 1,000 fixes/s** on a laptop, 99.8% within 0.5 s and all within 1 s, since tracking-api writes a batch to Redis in one call ([ADR 0021](docs/adr/0021-progress-to-redis-in-one-script-call-per-batch.md)); before that, it fell behind there, and updates took 30 to 148 s ([ADR 0020](docs/adr/0020-load-test-with-simulated-devices-and-a-shorter-session-timeout.md)). **5,000 fixes/s not measured yet:** at 2,000, the laptop itself ran out. **0.31 s** at 20 fixes/s ([ADR 0019](docs/adr/0019-traces-with-the-opentelemetry-agent-metrics-in-prometheus.md)) |
| ETA error, median / p90 | well below distance over current speed | **1.2 / 4.7 min** from travel-time history, against 4.8 / 13.0 min naive; for stops more than 30 min ahead, 2.8 / 6.2 against 13.4 / 20.5, and not late on average ([ADR 0016](docs/adr/0016-why-etas-ran-late-far-ahead.md)) |
| Coverage of the 90% delivery window | about 90%, vs a naive estimate | **89.6%** over eight test weeks (single weeks 88.3 to 92.1%), 7.0 min wide on average; 89.8 / 89.6 / 89.2% for stops up to 15, 15 to 30 and over 30 min ahead. Naive ETA ± 15 min: 91.9% overall, but 58.4% over 30 min ahead, and 23.9 min wide ([ADR 0017](docs/adr/0017-delivery-windows-by-split-conformal-prediction.md)) |
| Messages to customers | few, and the last window told still holds | **1.48 window messages per stop**, and the truck came more than 5 min outside the last window told at 1.9% of stops (3.1% after a hold-up). Only the first window: 9.2% (62.7% after a hold-up). Every new window: 79 messages per stop ([ADR 0018](docs/adr/0018-notifications-by-tolerance-and-rate-limit.md)) |
| False "arrived" alerts | far fewer than a naive geofence | **0.3 per 100 stops**, 1.0% of stops missed; a naive 75 m geofence: 263 per 100 stops; with a 60 s timer: 5.6, and 9.0% missed ([ADR 0009](docs/adr/0009-arrival-as-a-dwell-based-state-machine.md)) |
| Recovery after killing a Streams instance under load | measure it | **12 s** until the lag was back to normal after `kill -9` of one of two tracking-streams instances, at 300 fixes/s on a laptop, with a 10 s session timeout; 48 to 49 s with Kafka's default of 45 s, with or without a standby replica. No request failed ([ADR 0020](docs/adr/0020-load-test-with-simulated-devices-and-a-shorter-session-timeout.md)) |

Each number is published with the setup that produced it. The arrival numbers come from 300 simulated trips
with known true visits, the ETA numbers from 70 simulated trips after four weeks of simulated history in a
simulated city's traffic, the window numbers from eight weeks of 210 simulated trips, each calibrated on the
week before, and the messages from four more weeks, with a fifth of the trucks held up for 5 to 20 minutes on the
way; none from real trucks. A first small-scale run on a laptop (10 trucks, two broker faults)
is written up in [docs/architecture.md](docs/architecture.md#first-local-measurements-2026-12-11). The latency
at 1,000 fixes/s comes from 150 s of the load test at full load, and the one at 20 fixes/s from 12 minutes of 20
simulated trucks, both on a laptop and measured by tracking-api from the ingest API's receipt of each fix; the
target was "device time to SSE push" until ADR 0019, which says why it changed. The load and
recovery numbers come from one laptop that also ran Gatling and the infrastructure; ADR 0020 and ADR 0021 give the
setup.

## Roadmap

**Week 1: walking skeleton to live map**
- [x] Avro contracts and Schema Registry
- [x] Fleet simulator with GPS noise, signal loss and late backlogs
- [x] Ingest API → `gps-raw`
- [x] Kafka Streams: latest position per route, by event time
- [x] `route-plans` topic and snap-to-route progress
- [x] Naive ETA per stop
- [x] Tracking API (Redis + SSE) and a map page
- [x] Container images for the apps, so `docker compose up` runs everything

**Week 2: honest ETAs and arrivals**
- [x] Arrival state machine, and its false-arrival rate against a naive geofence
- [x] Deduplicate fixes by `pingId` with a windowed store
- [x] Fix history in PostgreSQL/PostGIS (the official amd64 image, emulated on Apple Silicon: ADR 0014)
- [x] Nightly segment travel-time quantiles, joined as a `GlobalKTable` (map tiles by hour: ADR 0015)
- [x] Find why ETAs run late far ahead: how it was measured, stops taking longer than planned, and progress that
  froze when a driver swapped two stops (ADR 0016)
- [x] Calibrated windows (split conformal) and a coverage report: per bin of how far ahead the ETA puts the stop,
  calibrated on the ETAs that were shown (ADR 0017)
- [x] Notifier: a tolerance around the window told, a rate limit, and each message once (ADR 0018)
- [x] OpenTelemetry traces across Kafka hops; Grafana dashboard (ADR 0019)

**Week 3: prove it**
- [ ] Terraform: ECS Fargate and MSK, with a budget alarm set first and `terraform destroy` after: written and
  checked in CI, not applied yet (ADR 0022)
- [ ] Gatling load test up to 5,000 fixes/s: the test is built (ADR 0020), and on a laptop the platform keeps up
  at 1,000 fixes/s since tracking-api writes each batch to Redis in one call (ADR 0021); at 2,000 the laptop
  itself runs out, so the steps up to 5,000 run on AWS
- [x] Kill a Streams instance under load and measure recovery (ADR 0020)
- [ ] Fill in the numbers above

## License

[MIT](LICENSE)
