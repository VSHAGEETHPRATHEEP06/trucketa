# TruckETA architecture

This page describes the target system and marks what is built today. Decisions and their alternatives are in
[`docs/adr`](adr/).

## Goals

- Track thousands of trucks from noisy GPS that arrives late and out of order.
- Give each stop a delivery window that is **calibrated**: a 90% window contains the real arrival about 90% of
  the time.
- Confirm an arrival only with evidence, never from one fix inside a geofence.
- Push a change to the customer within two seconds of the fix, and only when it matters.
- Survive the loss of any single instance without losing or double-counting data.

Not goals: route planning (TruckETA consumes planned routes), driver apps, billing.

## Components

```mermaid
flowchart LR
    sim["fleet-simulator<br/>hazards, noise, signal loss,<br/>late backlogs, resends"]:::built
    ing["ingest-api<br/>POST /v1/pings<br/>POST /v1/route-plans"]:::built
    raw[("gps-raw<br/>key = routeId")]:::built
    plans[("route-plans<br/>compacted")]:::built
    ts["tracking-streams<br/>drop resends, position by event time,<br/>progress along the plan, naive and<br/>history ETAs, delivery windows,<br/>arrival detection"]:::built
    pos[("route-positions<br/>compacted")]:::built
    prog[("route-progress<br/>compacted")]:::built
    se[("stop-events")]:::built
    api["tracking-api<br/>Redis, REST, SSE,<br/>map page"]:::built
    nt["notifier<br/>first window, a new one only<br/>beyond 5 min, at most every<br/>5 min; arrival once"]:::built
    nf[("notifications")]:::built
    hs["history<br/>batch writer, once per fix,<br/>daily partitions, 14 days,<br/>ETAs once a minute"]:::built
    pg[("PostgreSQL + PostGIS<br/>fix, stop_event, eta_snapshot")]:::built
    q["travel-times<br/>nightly job: tile paces<br/>by hour, last 4 weeks;<br/>windows from last week's ETAs"]:::built
    stt[("segment-travel-times<br/>compacted, 1 partition")]:::built
    sr["Schema Registry<br/>BACKWARD"]:::built

    sim --> ing --> raw --> ts --> pos
    ing --> plans --> ts --> prog --> api
    ts --> se --> api
    plans --> api
    prog --> nt --> nf --> api
    se --> nt
    raw --> hs --> pg
    se --> hs
    prog --> hs
    pg --> q --> stt -- "GlobalKTable" --> ts
    ing -.- sr
    ts -.- sr

    classDef built fill:#d8f3dc,stroke:#2d6a4f,color:#1b4332
```

Green is built and tested.

| Component | Status | Responsibility |
|---|---|---|
| `contracts` | Built | Avro schemas and generated classes for every topic and state store |
| `fleet-model` | Built | Simulated trucks with route hazards and city traffic, devices that add noise, lose signal and sometimes send an upload twice, and the true visits as ground truth. A plain library, shared by the simulator, the load test and the evaluations |
| `travel-model` | Built | Map tiles, hour buckets, traversals, pace histograms, and the travel-time model with its fallbacks. A plain library, shared by the nightly job, tracking-streams and the ETA evaluation |
| `fleet-simulator` | Built | Runs a fleet of simulated trucks in real time. Sends each trip's plan before its first fix |
| `load-test` | Built | Gatling: one virtual user per simulated truck, uploading every 5 s, with a check on every request ([ADR 0020](adr/0020-load-test-with-simulated-devices-and-a-shorter-session-timeout.md)) |
| `ingest-api` | Built | Validate fixes and plans, reject bad clocks, write to `gps-raw` and `route-plans` durably |
| `tracking-streams` | Built: resend filter, position, progress, naive and history ETAs, calibrated delivery windows, arrival detection | Per-route state by event time |
| `notification-model` | Built | What the customer of each stop is told, and when, as plain Java rules shared by the notifier and its evaluation (ADR 0018) |
| `streams-support` | Built | Avro serdes, the Streams health check and thread replacement, shared by both Streams apps |
| `tracking-api` | Built | Latest plan, progress, stop states and messages to customers in Redis, REST, SSE stream, and the map page |
| `history` | Built | Every fix and stop change, once, and the ETAs shown once a minute, in PostgreSQL/PostGIS for 14 days |
| `notifier` | Built | Tells each stop's customer its window, a new one only when it no longer holds, and the arrival, each once (ADR 0018) |
| `travel-times` | Built | Nightly job: rolls up the fix history into tile paces by hour, calibrates delivery windows on the last week's ETAs, and publishes the model (ADR 0015, ADR 0017) |
| `observability/` | Built | Settings for Prometheus, Tempo, Grafana and the OpenTelemetry agent, and the TruckETA dashboard (ADR 0019) |

## Topics

| Topic | Key | Value | Cleanup | Producer | Consumers | Status |
|---|---|---|---|---|---|---|
| `gps-raw` | routeId | `GpsPing` | delete, 7 days | ingest-api | tracking-streams, history | Built |
| `route-plans` | routeId | `RoutePlan` (depot, ordered stops, dwell, planned speed, version) | compact | ingest-api (`POST /v1/route-plans`) | tracking-streams, tracking-api | Built |
| `route-positions` | routeId | `RoutePosition` | compact | tracking-streams | none yet (inspection) | Built |
| `route-progress` | routeId | `RouteProgress` (distance along the route, off-route flag, speed, naive and history ETA per stop, the delivery window around the history ETA, when each stop was reached) | compact | tracking-streams | tracking-api, history, notifier | Built |
| `stop-events` | routeId | `StopEvent` (a stop's state change, with its evidence) | delete, 7 days | tracking-streams | tracking-api, history, notifier | Built |
| `notifications` | routeId | `Notification` (one message to a stop's customer: its first window, a changed window with the one before, or the arrival; with an id that is the same however often it is derived) | delete, 7 days | notifier | tracking-api | Built |
| `segment-travel-times` | segmentId (a tile, or `city`) | `SegmentTravelTimes` (pace per hour bucket: mean, p10, p50, p90, and where it comes from; on the `city` record, the dwell ratio and the window calibration) | compact, 1 partition | travel-times | tracking-streams (`GlobalKTable`) | Built |

All tracking topics have the same partition count (6 locally), so they are co-partitioned (ADR 0004). The
exception is `segment-travel-times`: one partition, read whole by every tracking-streams instance. Topics are
created by `deploy/create-topics.sh`, which `kafka-init` runs locally, and a one-off ECS task, started by
Terraform, in AWS (ADR 0008).

## Event time and late data

A device that loses signal sends its live fix first and the backlog afterwards. The tracking topology:

1. Uses `deviceTime` as the record timestamp (`DeviceTimeExtractor`).
2. Keeps the fix with the greatest `deviceTime` as the route's position. Older fixes are counted in
   `outOfOrderCount` but do not move the truck.
3. Rejects, at the ingest API, fixes more than 2 minutes ahead of the server clock.

In a local 60-second run with 20 simulated trucks and frequent signal loss, the late backlog fixes were all
counted, and none of them moved a truck backwards.

## Device resends

A device that misses the 202 for an upload sends the same fixes again, so `gps-raw` can hold a fix twice. The
first processor in the topology (`ResendFilter`) drops a fix whose copy was received less than 10 minutes before
or after it (ADR 0013):

- A copy is a fix from the same truck with the same `pingId` and the same device time. Matching the device time
  too means that a device that reuses ids, for example after a restart, does not lose fixes.
- The ids are kept in a RocksDB window store at the time the ingest API received each fix. The window runs on
  receive time because the uploads most likely to be resent are large backlogs, whose fixes can be older than
  any window on device time.
- Every copy dropped is counted in the Streams metric `resent-fixes-dropped-total`; Micrometer exports it as
  `kafka.stream.processor.node.resent.fixes.dropped.total`.
- A copy that comes later than the window is treated like any late fix: counted, never applied.

Simulated trips whose devices resend 5% of their uploads give exactly the same positions, progress and stop
events as the same trips without the copies (`DeviceResendsTest`).

## Route progress and the naive ETA

`tracking-streams` joins each new position with the route's plan (a KStream–KTable join; both topics are keyed by
routeId and co-partitioned) and keeps the last progress per route in a state store. `ProgressTracker` then:

1. Projects the plan onto a flat plane around the depot (metres; within a few metres across a city, well inside GPS noise) and
   builds the path depot → stops in sequence order → depot.
2. Snaps the fix onto that path, but only within a window from 50 m behind the last progress to whichever is
   further ahead: 300 m, or 35 m/s × elapsed time. A road that doubles back near an earlier leg therefore
   cannot pull the truck onto the wrong leg. Within the window, a fix goes to the earliest point along the path
   within 25 m of the nearest point, so where the path turns back on itself after a stop, GPS error cannot put
   the truck past the stop before it gets there.
3. Never moves progress backwards. A fix more than 150 m from the path marks the route off route and keeps its
   progress where it was. If the fix before was off route too, and this one is within 50 m of a later stop, the
   driver has changed the order: progress moves on to that stop, and the stops before it count as passed
   (ADR 0016).
4. Estimates speed as a moving average of progress over time, ignoring samples below 1 m/s (stopped) and above
   35 m/s (GPS jumps).
5. Gives every stop not yet passed an ETA: remaining distance ÷ estimated speed, plus the planned dwell at each
   earlier stop still ahead. A new plan version restarts progress. The route is completed within 40 m of its end.

This is the baseline (`etaModel = "naive-v1"`) that the history ETA and its delivery windows are measured against.

## Travel times and the history ETA

A nightly job, `travel-times`, turns the fix history into travel times, and tracking-streams uses them for a
second ETA (ADR 0015):

- **Segments are zoom-16 map tiles,** about 600 m across in Colombo, with no road network or map matching. Each
  route's fixes are cut into tile traversals: how long the truck took to cross each tile. Time at stops (from the
  stop events), waiting at the depot and bad fixes are left out; red lights and traffic stay in.
- **48 hour buckets:** the hours of a weekday and of a weekend day, local time. Each tile and bucket gets a
  histogram of paces in s/km, rolled up once per day into the job's own schema, so the model can use four weeks
  although the history keeps fixes for two.
- **The model:** a tile's own pace in an hour with at least 20 traversals behind it, else its pace over all hours
  scaled to that hour, else the city's. It goes to `segment-travel-times` in one Kafka transaction, the `city`
  record last, and tracking-streams reads it as a `GlobalKTable`. A reader uses only the tiles of the build the
  `city` record names.
- **Dwells:** the job also sums how long the stop visits that departed took, against their planned dwells. Once
  the 28 days hold 20 visits, the ratio goes on the `city` record (ADR 0016).
- **History ETA (`history-v2`):** the remaining path, tile by tile at the pace of the hour the truck will get
  there, with the driving time scaled by how much slower or faster than the history this truck has been on this
  route. Each planned dwell on the way is multiplied by that ratio, and a truck parked at a stop first finishes
  its dwell there. It is in `route-progress` next to the naive ETA, and the map shows it.

On simulated trips with city traffic (four weeks to learn from, a week to test on, 9,680 ETAs), the median
absolute error is 1.2 minutes against 4.8 for the naive ETA, and the p90 4.7 against 13.0. For stops more than
30 minutes ahead it is 2.8 against 13.4 (median). Grouped by how far ahead the ETA itself put the stop, the
history ETA is right on average there (median bias −0.2 minutes), while trucks got there 12.2 minutes later than
the naive ETA said. ADR 0015 describes the model. ADR 0016 has the current tables, what each part adds, why the
ETAs used to run late far ahead, and what the evaluation does not cover.

End to end on the laptop (2026-12-12): the infrastructure ran in containers, the services ran as host JVMs, and
20 simulated trucks drove with city traffic. The job ran twice with `--trucketa.travel-times.include-today=true`.
Each run took under 5 seconds from start to exit, and each published one build. The next snapshot of
`GET /v1/routes` came at most 5.4 s after a publish, and in it every route that had sent a fix since then was on
the new build. The map showed the history ETA. This run only shows that the parts work together. The model came
from the same trucks' first minutes, so the run says nothing about accuracy.

## Live updates to the map

`tracking-api` copies `route-plans`, `route-progress`, `stop-events` and `notifications` into Redis
(`trucketa:plan:<id>`, `trucketa:progress:<id>` and its device time in `trucketa:progress-time:<id>`, a hash
`trucketa:stops:<id>` with one status per stop, and a hash `trucketa:notifications:<id>` with one message per
notification id, all with a 36-hour TTL, plus a sorted set of active routes). It publishes each accepted update on
the Redis channel `trucketa:live:<event>:<id>`, where the event is `progress`, `stop` or `notification`. Every API
instance subscribes to those channels and pushes the update to its Server-Sent Events clients under that event
name, in the order they were published, so a browser receives every route's updates whichever instance read them
from Kafka (ADR 0011).

- Redis is a cache: replaying the topics rebuilds it. An update no newer (by device time) than the one stored is
  dropped, and so is a stop change already applied, so a replay never sends old positions or stop states to the
  map.
- Progress, nearly all of the traffic, goes to Redis a poll at a time: one script call per batch compares each
  update's device time with the stored one and, only if it is newer, stores and publishes it, in one step
  (ADR 0021). So Redis runs as one primary, not in cluster mode.
- A stop's status folds its changes together: the latest state, when the truck arrived and when it left.
- A message to a customer is stored only if its id is new (`HSETNX`), and published only then, so a copy is
  shown once.
- `GET /v1/routes/{id}/stream` sends the current progress, stop statuses and messages first, then every newer
  update; `GET /v1/stream` sends every route's updates, for the dispatcher map at `/`. The map marks each stop as
  approaching, truck at the stop, or visited, gives the next stop's delivery window once there is one, and says
  what that stop's customer was told. `GET /v1/routes/{id}/notifications` lists a route's messages.
- On shutdown the API closes its streams first; browsers reconnect at once, to an instance that is still up.

## First local measurements (2026-12-11)

Setup: one laptop (8 GB RAM, Docker VM with 4 GB), every service in containers (`--profile apps`), 10 simulated
trucks at about 100 km/h with 4 stops each, one fix per second (about 10 fixes/s), GPS noise 8 m, and signal
loss with late backlogs. 330 s, 20 routes, 2,588 updates recorded at the browser end of `/v1/stream`. These are
small-scale numbers; the load test in week 3 replaces them.

| What | Result |
|---|---|
| Device time to SSE push | p50 0.21 s, p90 0.48 s, p99 9.2 s (late backlogs and two broker faults included) |
| Updates out of order, or progress moving backwards | 0 |
| Routes completed | 10 of 10 first trips, every stop passed |
| Broker restarted under load | Streams rebalanced once and stayed UP; the map was silent for 15 s; full rate within 30–60 s |
| Broker killed (`SIGKILL`) and restarted | Streams stayed RUNNING with no rebalance; clients retried until the broker was back |
| Naive ETA, absolute error (median / p90) | under 30 s ahead: 4.3 s / 12.4 s; 30–60 s: 9.8 s / 22.9 s; 60–120 s: 17.4 s / 42.9 s; over 120 s: 27.2 s / 66.8 s |

The naive ETA runs late on average at longer horizons (+19 s at 60–120 s ahead, +30 s beyond), which points
at its speed estimate. The same run with the laptop's other Docker projects running swapped and starved the
broker; that run is the context of ADR 0012.

## Arrival detection

`tracking-streams` joins every fix with its route's plan and runs `ArrivalTracker`, one state per route in a state
store (ADR 0009):

```mermaid
stateDiagram-v2
    [*] --> EN_ROUTE
    EN_ROUTE --> APPROACHING: a fix within 500 m
    APPROACHING --> EN_ROUTE: beyond 750 m, never stopped (drove past)
    APPROACHING --> AT_STOP: stopped 60 s within 75 m (120 s if out of sequence)
    AT_STOP --> DEPARTED: 2 moving fixes beyond 100 m, or arrived elsewhere
    DEPARTED --> [*]
```

- **The dwell belongs to the truck, not to a stop:** the truck is stopped or not, from device speed. The dwell's
  average position leaves out GPS jumps, and one dwell can confirm two stops at the same address.
- **Out of sequence:** a stop that is not next in the plan needs twice the dwell, because a red light beside a
  later customer is more common than a driver changing the order.
- **Event time:** after a silence, fixes are held until the device's backlog has filled it, so a stop the truck
  made while offline is still confirmed, in device-time order.
- Every change goes to `stop-events` with its evidence. Only `AT_STOP` is a confirmed arrival; its event time is
  when the truck stopped, and its confirmed time is when the evidence was complete.
- **Departure time:** the last stopped fix of the dwell that confirmed the arrival. A red light just past the stop
  is not more time at it (ADR 0016). `DEPARTED` says how long the stay took, and every stop event carries the
  plan's dwell, so the travel-time job can learn how much longer stops take than planned.

Measured on 300 seeded simulated trips (1,800 deliveries) with GPS noise and jumps, red lights beside later
stops, swapped stops and late backlogs, scored against the simulator's true visits:

| Rule | False alerts per 100 stops | Missed stops | Alert delay after parking, median |
|---|---:|---:|---:|
| Naive geofence, 75 m | 263.3 | 0.4% | −7 s |
| Geofence, 75 m, inside for 60 s | 5.6 | 9.0% | 55 s |
| Dwell rules | 0.3 | 1.0% | 60 s |

ADR 0009 has the full table, what each rule adds, and what the remaining errors are.

End to end on the laptop (2026-12-11): 10 simulated trucks for 16 minutes with the quick-demo settings from the
README, the services on the host, and Kafka, Schema Registry and Redis in Docker. All 28 stops of the 7 routes
that finished were confirmed visited, in plan order. Device time to SSE push stayed where week 1 left it (p50
0.24 s, p90 0.46 s, p99 0.78 s over 509 updates in one minute), and a stop change reached the browser a median
0.25 s after the fix that confirmed it. None of those routes had swapped stops, so the out-of-sequence rule was
exercised only by the evaluation.

## Fix history

The `history` service copies every fix from `gps-raw` and every stop change from `stop-events` into PostgreSQL
with PostGIS (ADR 0014), and once a minute the ETAs in `route-progress`. The fixes are what the travel-time job
rolls up (ADR 0015). The ETAs and the arrivals are what delivery windows are calibrated on and scored against
(ADR 0017).

- **Once in the tables, from at-least-once delivery:** a batch listener stores each poll (up to 500 records) in
  one transaction, then commits the offsets. If it crashes in between, the batch is stored again. Primary keys
  (device time, truck and `pingId` for a fix; the event id for a stop change) with `ON CONFLICT DO NOTHING` keep
  the first copy. That also removes device resends, however late they arrive.
- **Positions are `geography(Point, 4326)`**, so distances come out in metres.
- **One partition per UTC day of device time**, created when the day's first fix arrives. Every hour, days older
  than the retention period (14 days) are dropped whole, and their stop events and ETA snapshots deleted. A fix
  from before the retention period is counted (`trucketa.history.fixes.too.old`), not stored. There is no default
  partition.
- **ETA snapshots:** a third listener keeps the first progress of each route in each minute of device time, one
  row per stop still ahead, with both ETAs, the window and the model build. The minute last stored per route is
  remembered once its batch has committed, so the rest of the minute never reaches the database. The primary key
  (route, stop, minute) keeps the first copy after a redelivery or a restart.
- **Database down:** each batch is retried with back-off (2 s, growing to 30 s) until it is stored. The records
  wait in Kafka, which keeps `gps-raw` for 7 days, and tracking does not depend on the history at all.

End to end on the laptop (2026-12-12): 30 simulated trucks for 12 minutes with the quick-demo settings and 5% of
uploads resent, the services on the host, and Kafka, Schema Registry, Redis and PostgreSQL in Docker. `gps-raw`
held 23,093 records, and tracking-streams dropped 1,193 resends. The history held exactly the other 21,900 fixes,
and the 396 stop changes in `stop-events`: the window store in Streams and the primary key in PostgreSQL agreed
on every copy. Replaying both topics from the start changed neither table (same checksums). Rebuilding them from
Kafka into empty tables took 5.4 s, about 4,000 fixes/s on the emulated database, and gave the same rows. A fix
takes 363 bytes on disk with its indexes; ADR 0014 has the breakdown and what it means at the target rate.

## Delivery windows

Each history ETA gets a window meant to hold the real arrival 9 times in 10 (ADR 0017):

- **Split conformal prediction, by horizon.** Past errors (actual minus predicted arrival) are grouped by how far
  ahead the ETA put the stop, in bins from 0, 5, 10, 15, 20, 25, 30, 40, 50, 60 and 90 minutes. A bin with fewer
  than 200 errors is pooled with the next. In each, the window runs from the ⌊0.05(n+1)⌋-th smallest error to the
  ⌈0.95(n+1)⌉-th. If the coming days miss the way the last ones did, at most 5% of arrivals come before a window
  and at most 5% after it.
- **Calibrated on the ETAs that were shown.** Each night, the travel-times job joins the last 7 days of ETA
  snapshots with the first arrival at each stop. Those ETAs came from models that had not seen their day, so the
  errors are out of sample. The bins go on the `city` record of `segment-travel-times`. The job also logs how the
  windows shown in those days did.
- **In tracking-streams,** every stop with a history ETA gets `windowStart` and `windowEnd` in `route-progress`.
  A window never starts before the fix it comes with. There are no windows until 200 ETAs have been scored.

On simulated trips, calibrated on one week and tested on the next over eight such pairs of weeks (239,017
windows), the 90% window held 89.6% of arrivals: 89.8%, 89.6% and 89.2% for stops up to 15, 15 to 30 and more than
30 minutes ahead, with 5.2% of arrivals before it and 5.2% after. Single weeks ranged from 88.3% to 92.1%. Windows
were 7.0 minutes wide on average. Naive ETA ± 15 minutes held 91.9% overall, but only 58.4% more than 30 minutes
ahead. On trips where the driver swapped two stops, the windows held about half the arrivals (53.1% in the first
test week). ADR 0017 has the tables, the alternatives tried and the caveats.

End to end on the laptop (2026-12-12), with 20 simulated trucks: after they had driven for 12 minutes, the job
calibrated windows on 378 of their ETAs, in one horizon bin, as no stop was far ahead. The notifier told the first
window 3.7 s after the publish, and the map gave each truck's next stop its window. This shows the parts working
together; ETAs from one evening say nothing about coverage.

## Notifications

The `notifier` decides what the customer of each stop is told, and when (ADR 0018). It is a Kafka Streams app
of its own, reading `route-progress` and `stop-events` and writing `notifications`:

- **`WINDOW`:** the stop's window, rounded out to whole minutes, once the truck has driven part of its route.
- **`WINDOW_CHANGED`:** the current window, once it reaches more than 5 minutes outside the window told at either
  end, and no sooner than 5 minutes of device time after the stop's previous window. A change that is gone by
  then is not told.
- **`ARRIVED`:** the first confirmed arrival at the stop; nothing more is told for the stop after it.
- **Each message once:** the two processors share one state store, with a record per route of what each stop's
  customer has been told. A record is written only when a message is sent, in the same exactly-once transaction
  as the message. A message's id is `routeId/stopId/kind/deviceTime`, and tracking-api stores and pushes each id
  once.
- **Replayable:** the rules read device time, never a clock, so the same updates give the same messages with the
  same ids. A first start begins each partition at its first record from the last 15 minutes, so a backlog that
  reached the topic after that record is read too, however old; later starts go on from their offsets.
  Routes without a message for 36 hours of device time are forgotten.

Scored on 840 simulated trips over four weeks (5,040 stops), with a fifth of the trucks held up once for 5 to 20
minutes, which the windows had not been calibrated for. With the defaults, the customer of a stop got 1.48 window
messages on average, and the truck came more than 5 minutes outside the last window told at 1.9% of stops (3.1%
of the stops after a hold-up). Told only the first window, it was 9.2% (62.7% after a hold-up). Told every new
window, customers got 79 messages per stop. 4,965 of the 5,040 arrivals were told correctly by ADR 0009's test.
ADR 0018 has the table of policies and what it does not cover.

End to end on the laptop (2026-12-12): the same 20 trucks, with the notifier started 18 minutes after them. None of
the 15 arrivals before its starting points was told, and each of the 176 after them was told once; two of those
came from a truck's backlog and were 24 and 44 seconds older than the 15 minutes. Killed with `kill -9` and started
again 30 s later, the notifier found its store without a checkpoint, so, under exactly-once, it wiped the store and
restored it from the changelog. It was running 17 s after it started and went on from its committed offsets. Over
17 minutes the topic held 259 messages (83 windows and 176 arrivals) with 259 distinct ids. tracking-api held the
same ids, and the live stream pushed each once. The trips were short and had no hold-ups, so no `WINDOW_CHANGED`
was sent; the tests and ADR 0018's evaluation cover it.

## Delivery guarantees

| Hop | Guarantee | How |
|---|---|---|
| Device → ingest | At least once | 202 only after `acks=all` for the whole batch; 503 + `Retry-After` otherwise |
| Ingest → `gps-raw` | No duplicates from producer retries | Idempotent producer |
| Inside Streams | Exactly once | `exactly_once_v2`: input offsets, state and output in one transaction |
| Device resends | Dropped within 10 minutes of the first copy | Same truck, `pingId` and device time, in a window store on receive time (ADR 0013) |
| Streams → consumers | Committed data only | `isolation.level=read_committed` |
| Kafka → history | Each fix and stop change stored once; the first ETAs of each route and minute | One transaction per batch, offsets committed after it; primary keys with `ON CONFLICT DO NOTHING` (ADR 0014, ADR 0017) |
| travel-times → tracking-streams | A whole build or none | One Kafka transaction per build; readers see committed data only, and use the tiles of the build the `city` record names (ADR 0015) |
| Streams → `notifications` | Each message once, with the state that says it was sent | `exactly_once_v2` in the notifier; ids derived from the update behind the message (ADR 0018) |
| Kafka → Redis → browser | Latest state, replay-safe; each message to a customer once | Updates no newer than the stored state are dropped, compared and stored in one step by a Redis script (ADR 0021); messages are stored only under a new id (`HSETNX`); Redis can be rebuilt from the topics |

## Scaling and failure

- **Throughput:** Streams instances scale up to the partition count of `gps-raw`. The load-test target is
  5,000 fixes per second; partitions will be sized from that, with headroom. The first run, on a laptop, found
  the first limit in tracking-api, not in Kafka Streams: at 1,000 fixes a second it read about 230 progress
  updates a second, each with four Redis calls in a row on one listener thread, and fell behind, while
  tracking-streams kept up ([ADR 0020](adr/0020-load-test-with-simulated-devices-and-a-shorter-session-timeout.md)).
  With one Redis call per batch, it read all 944 a second, and 99.8% of updates reached the map within 0.5 s. At
  2,000 fixes a second the laptop itself ran out (CPU at 98%, swapping), and tracking-streams fell behind first
  ([ADR 0021](adr/0021-progress-to-redis-in-one-script-call-per-batch.md)). Higher rates are for the AWS run.
- **Failed stream thread:** replaced automatically, which is safe under exactly-once; after 10 failures within
  10 minutes the client shuts down and `/actuator/health` reports DOWN, so the orchestrator replaces the
  instance (ADR 0012).
- **Instance crash:** state stores are rebuilt from their changelog topics: compacted ones, and for the fix-id
  store one that keeps the resend window plus an hour. With
  `num.standby.replicas=1`, another instance already holds a warm copy. Measured on a laptop at 300 fixes a
  second, after a `kill -9` of one of two instances: the lag was back to normal in 12 s, because tracking-streams
  sets `session.timeout.ms` to 10 s; with Kafka's default of 45 s it took 48 to 49 s, with or without a standby
  replica, as the state was only minutes old ([ADR 0020](adr/0020-load-test-with-simulated-devices-and-a-shorter-session-timeout.md)).
- **Kafka unreachable:** the ingest API fails requests after 5 s with 503 instead of hanging; devices retry.
- **PostgreSQL unreachable:** the history service retries each batch until it is stored, and falls behind in
  Kafka meanwhile; tracking and the map carry on. The travel-times job fails and exits with 1; tracking keeps
  the last build it published.
- **Notifier down or behind:** tracking and the map carry on, and the updates wait in `route-progress` and
  `stop-events`. When it catches up from its committed offsets, it tells what it would have told at the time,
  late. Each message carries the device time behind it, so a sender can drop the stale ones (ADR 0018).

## Observability

Every service runs with the OpenTelemetry Java agent and exposes its metrics at `/actuator/prometheus` (ADR 0019).
Tempo keeps the traces and Prometheus the metrics, and Grafana shows both on the TruckETA dashboard, at
http://localhost:3001.

- **Traces:** the agent writes the trace context into a `traceparent` header on every Kafka record it sends, and
  continues the trace where the record is read. A sampled batch of fixes is one trace: from the simulator's POST
  through `gps-raw`, tracking-streams, `route-positions` and `route-progress` to tracking-api and the notifier, and
  through `notifications` back to tracking-api. The history reads in batches, so each of its batch spans links to
  the traces of its records instead. One trace in ten is kept, chosen where it starts.
- **No record cache on positions:** tracking-streams' position aggregate forwards each position while its fix is
  processed. With Kafka Streams' record cache, positions went on at the next commit, outside the processing of any
  fix, so each fix's trace ended in tracking-streams.
- **Service map:** Tempo works out from the traces which service feeds which, how often and how fast, and writes
  it to Prometheus, where Grafana reads it.
- **Latency:** tracking-api times each progress update it publishes to the map: from when the ingest API received
  the fix (`trucketa.live.latency{since="received"}`), and from the fix's device time (`since="device"`).
- **Dashboard:** fixes in and updates out, both latencies, the ingest API's latency, messages to customers, records
  processed, consumer lag, records dropped on purpose, each service's state, heap and CPU, the service map, and the
  latest traces of fixes.

End-to-end run (2026-12-13): the five services and the simulator on the host with the agent, ingest-api later in
its container, 20 simulated trucks, about 21 fixes a second. Every dashboard query returned data, and each sampled
trace of fixes checked spanned the simulator, ingest-api, tracking-streams, tracking-api and the notifier, with no
span missing its parent. Over 12 minutes, 12,515 progress updates were published 0.16 s (p50) and 0.31 s (p99)
after the ingest API received their fixes, all within 1 s. In one trace, tracking-api read a fix's progress about
140 ms after the simulator posted it; most of that went to tracking-streams' sends, which Kafka Streams batches for
up to 100 ms and commits every 100 ms under exactly-once (ADR 0019).

## Local and AWS

| Concern | Local (`docker-compose.yml`) | AWS (Terraform in `deploy/aws`, not applied yet: ADR 0022) |
|---|---|---|
| Kafka | `apache/kafka` 4.4, one KRaft node | MSK with two Standard brokers (`kafka.m7g.large`), TLS; topics from the same script, with two replicas |
| Schema Registry | `cp-schema-registry` container | The same image on ECS Fargate |
| Services | `java -jar`, or containers with `--profile apps` | ECS Fargate on arm64, the same images from ECR; two tasks each of ingest-api, tracking-streams and the notifier |
| Nightly job | `docker compose run travel-times`, or `java -jar` | An ECS task on an EventBridge Scheduler schedule, 04:00 Colombo time |
| Redis | `redis` container | ElastiCache for Redis OSS 7.1, one node, cluster mode disabled (ADR 0021), TLS |
| PostgreSQL + PostGIS | `postgis/postgis` container (`--profile db` or `apps`); amd64 only, emulated on Apple Silicon | RDS PostgreSQL 17 with PostGIS; the password from Secrets Manager |
| Traces and metrics | Tempo, Prometheus and Grafana containers (`--profile observability` or `apps`) | The same three on an EC2 ops instance; Prometheus finds the tasks through Cloud Map |
| Load test | Gatling on the laptop | Gatling on the ops instance, through the load balancer |
| Cost control | n/a | A budget alarm in `deploy/aws/base`, applied first and kept; `terraform destroy` of `deploy/aws/stack` after each demo |

## Planned security work

- Device authentication (per-device tokens, or mTLS at the load balancer) and per-device rate limits.
- Location data is personal data for drivers and customers. It is kept for a limited time (`gps-raw` 7 days,
  the history 14 days); next come no raw coordinates in logs, and access to the history limited by role.
- Least-privilege Kafka ACLs per service (ADR 0008). In AWS, the brokers do not authenticate clients yet; only
  security groups keep others out (ADR 0022).
- HTTPS at the load balancer in AWS, which needs a domain for its certificate (ADR 0022).
