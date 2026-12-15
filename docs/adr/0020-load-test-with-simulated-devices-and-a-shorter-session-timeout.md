# 20. A load test that drives simulated devices, and a 10 s session timeout for tracking-streams

- Date: 2026-12-13
- Status: Accepted

## Context

Week 3 of the roadmap asks for a load test up to 5,000 fixes a second, and for the recovery when a Kafka Streams
instance is killed under load. The AWS deployment is not built yet. This ADR records how the load is made, the
first run on a laptop, what it found, and the one setting the numbers changed.

## Decision

**Gatling drives simulated devices.** A new module, `load-test` (Gatling 3.16.1, Java DSL), runs one virtual user
per truck. Each truck uses the simulator's own model from `fleet-model`: a route of six stops around the depot, city
traffic, GPS noise and lost signal. Like a phone, it records a fix every second and uploads them every 5 seconds,
and a new route's plan goes before its fixes. One upload in a hundred is sent again, as when the acknowledgement is
lost, and an upload that fails is kept and sent with the next one, plan first. Every request is checked: 202, and
for fixes, the number accepted. The run fails if more than 1% of requests fail. A truck's random stream comes from
the run's seed and its number through `Seeds.scramble` (SplitMix64), which moved from the tracking-streams tests to
`fleet-model`, so that neighbouring trucks start apart.

**tracking-streams gives up on a silent instance after 10 s** (`session.timeout.ms`, 45 s by default). After a
`kill -9`, the killed instance's partitions wait until the group notices; with 45 s, that wait was 43 to 44 s of
the 48 to 49 s that its trucks' updates were held up. With 10 s, they were held up 12 s.

**One standby replica in AWS stays.** In these tests it made no difference, because the state was minutes old; the
reason for it is the restore at full size (below).

## Alternatives considered

- **The fleet simulator** as the load: it runs trucks in real time with no ramp, no latency per request and no pass
  or fail. It stays for demos.
- **k6 or JMeter:** the device model would have to be written again in JavaScript or as samplers. Gatling's Java DSL
  calls `fleet-model` directly, in the same Maven build.
- **Measuring the recovery from tracking-streams' own metrics:** a killed instance stops reporting. The broker's
  committed offsets do not, so the run read the lag on `gps-raw` from the broker every second.
- **Static membership** (`group.instance.id`) lets a restarted instance rejoin without a rebalance, but a crashed
  one is still found only when its session times out.
- **Keeping 45 s:** Kafka 3.0 raised the consumer default from 10 s to 45 s (KIP-735), so that short network or GC
  stalls in the cloud stop causing rebalances. Here a stall of 10 s costs about what a crash costs: the partitions
  move, and with a standby replica they move warm. A crash held up for 45 s costs every truck on the instance.

## Consequences

- New: the `load-test` module, `Seeds` in `fleet-model`, and `session.timeout.ms: 10000` in tracking-streams. How to
  run the load test is in the README.
- The target of a p99 under 2 s at 5,000 fixes a second is not met. At 1,000 fixes a second on the laptop,
  tracking-api fell behind (below). It is the next thing to fix: fewer round trips to Redis per update, and a
  consumer per partition. Then the load steps run again.
- An instance that sends no heartbeat for 10 s loses its partitions, even if it was only stalled.
- These numbers come from one laptop that ran everything, Gatling and an emulated PostgreSQL included. The AWS run
  measures the deployment.

## Run on a laptop, 2026-12-13

Apple Silicon, 8 cores, 8 GB of RAM, 4 GB of it for Docker; other Docker projects were stopped for the run. In
Docker: Kafka (one broker), Schema Registry, Redis, PostgreSQL (the amd64 PostGIS image, emulated), Prometheus and
Tempo. On the host: ingest-api, two tracking-streams instances (one stream thread each, three of the six partitions
each), tracking-api, the history and the notifier, each with the memory its container gets in Compose
(`-XX:MaxRAM` set to its `mem_limit`, so the same heap and the Serial collector), and with the OpenTelemetry agent,
sampling 1 trace in 100 instead of 10 so that the local Tempo kept up. Gatling ran on the same laptop. Kafka's log
segments were 16 MB, so that compaction could run within the hour.

### Load: 1,000 trucks

Steps of 1,000, 2,000, 3,000, 4,000 and 5,000 trucks were planned, each with its trucks started over a minute and
every truck then driving for four, so all of them drove together for three.
The run stopped after the first, because tracking-api had already fallen behind. In the 150 s at full load (15:33:20
to 15:35:50 UTC), with one standby replica:

- 1,007 fixes a second were received. The ingest API answered 190 requests a second in 9 ms at p50 and 100 ms at
  p99, with no errors; all 45,864 of Gatling's requests passed.
- tracking-streams kept up: its lag on `gps-raw` stayed under 100 fixes. So did the history (400 at most) and the
  notifier (67).
- tracking-api did not. tracking-streams sent 943 progress updates a second to `route-progress`, and tracking-api
  read 233. It fell 24,500 records behind on its largest partition. Of the 35,389 updates it put on the map in
  those 150 s, none took under 30 s from receipt, 8% took under 60 s, and the longest took 148 s. Once the load
  stopped, it caught up within two minutes.
- The cause: for each update, `RouteStore.saveProgress` makes four Redis calls one after another (read the stored
  progress, write, add to the route index, publish), on one listener thread for all six partitions, and each call
  crosses from the host into Docker's VM. tracking-api used 3% of the laptop's CPU, so it was waiting, not working.
- The laptop was at 96% CPU, but the services used 13% of it (tracking-streams 6%, tracking-api 3%). The rest went
  to everything else on it: Gatling, Docker's VM with Kafka, Redis and the emulated PostgreSQL, macOS's own
  processes, and swapping, with 3.3 to 3.6 GB of swap in use. No service came near its heap: 79 to 116 MB used, of
  307 MB (384 MB for tracking-streams).

### Killing a tracking-streams instance: 300 trucks

300 trucks, so that tracking-api kept up and the map shows what the crash itself costs. Three minutes after the
start, the instance that owned three of the six partitions got `kill -9`. Times are from the kill; "back to normal"
is the first moment after which the lag on `gps-raw` stays within twice its highest of the minute before, for 10 s.

| | Standby replica, 45 s | No standby, 45 s | Standby replica, 10 s |
|---|---|---|---|
| The group drops the killed member | 44.2 s | 42.7 s | 8.9 s |
| The other instance owns all six partitions | 47.2 s | 43.7 s | 10.9 s |
| Records it restored to take them over | 0 | about 395,000, in under 4 s | 0 |
| Highest lag on `gps-raw` | 7,691 fixes | 7,170 | 1,625 |
| Lag back to normal | 49.2 s | 47.7 s | 11.9 s |
| Live map p99 in the minute before (worst 15 s window) | 0.47 s | 0.44 s | 0.89 s |
| Live map back under 1 s at p99 (15 s windows) | after 75 s | after 70 s | after 25 s |
| Updates in the next 4 minutes more than 2 s / 30 s late | 9,600 / 3,594 of 68,248 | 9,118 / 3,051 of 68,411 | 1,455 / 0 of 68,735 |
| Gatling requests failed, of 27,271 (p99) | 0 (16 ms) | 0 (21 ms) | 0 (17 ms) |

- No request failed and nothing was skipped: the fixes waited in `gps-raw`, and the lag was back to normal 1 to 4 s
  after the survivor took the partitions over.
- The standby replica made no difference here. Without one, the survivor restored the killed instance's stores
  (fix ids, positions, progress, arrivals, plans) from their changelogs, about 395,000 records in under 4 s; with
  one, it had them already. The fix-id store's changelog keeps the resend window plus an hour of fixes, so at a
  steady 5,000 fixes a second the killed half would be about 10 million records, which at this rate would take well
  over a minute. That is arithmetic, not a measurement.
- Part of the worst minute on the map is tracking-api again: the held-up updates reach it at once, and it works
  through them at a few hundred a second.
