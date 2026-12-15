# 21. tracking-api sends a poll's progress to Redis in one script call

- Date: 2026-12-14
- Status: Accepted

## Context

The first load run on a laptop (ADR 0020) found the first limit in tracking-api, not in Kafka Streams. At 1,000
fixes a second, tracking-streams sent 943 progress updates a second to `route-progress`, and tracking-api read 233;
the map fell 30 to 148 s behind. For each update, `RouteStore.saveProgress` made four Redis calls, one after
another: read the stored progress, write the new one, add the route to the index of active routes, and publish the
update to the map (ADR 0011). They ran on one listener thread, and tracking-api used 3% of the laptop's CPU, so it
was waiting for Redis. 233 updates a second on one thread is 4.3 ms an update, about 1 ms a call.

## Decision

**A poll's progress updates go to Redis as one batch.** The progress listener takes the records of a poll together
(up to 500, Kafka's default `max.poll.records`), as the history service's listeners do. A record that cannot be
read is logged and skipped, as before.

**One Redis call per batch: a script.** `redis/save-progress.lua` gets the batch's updates in order. For each one,
it compares the update's device time with the one stored for its route, and only if the update is newer, it stores
the update, adds the route to the index and publishes the update to the map. It returns which updates it
published, and tracking-api counts and times those, as before. Redis runs a script with nothing in between, so the
comparison and the write are one step. Of two updates for one route in a batch, the second counts only if it is
newer than the first. Spring sends the script by its SHA-1, and sends it whole when Redis does not have it, as
after a restart of Redis (tested).

**The device time is stored next to the progress**, in epoch milliseconds, under
`trucketa:progress-time:<routeId>` with the same TTL, so the script compares two numbers instead of reading JSON.
Progress stored by the previous version has no such key, so the first update after the upgrade replaces it,
whatever its device time.

**Updates reach browsers in the order they were published.** Redis' listener container started a new thread for
each message, so two updates of a route published back to back, as a batch publishes them, could reach a browser
in either order. One thread hands them on now.

## Alternatives considered

- **A consumer per partition (`concurrency`), with the four calls as before.** ADR 0020 planned it next to fewer
  round trips. On its own, it gives at most six times the throughput, each call still a round trip, and with two
  API instances, half the consumers would have no partition. With one call per batch, one consumer kept up with
  everything it was sent in the runs below, up to 1,131 updates a second on average and 1,968 at the most over
  15 s, so it is not added. It may be needed at 5,000 fixes a second, and can be added then without other changes:
  each consumer would send its own batches.
- **A pipeline per batch: the reads, then the writes.** Two round trips per batch and no script. But the
  comparison and the write would no longer be one step: an instance that has lost its partitions while still
  finishing a batch could put an older position over a newer one. Spring Data Redis also runs a pipeline on a
  connection of its own, and without a pool, it opens a new one each time.
- **One script call per update:** a quarter of the round trips, but still one per update.
- **Keeping only each route's latest update in a batch:** fewer writes, but the map would skip positions, and the
  latency would be measured on fewer updates. Not needed at these rates.
- **Redis Functions (`FUNCTION LOAD`, `FCALL`)** stay loaded across restarts, but Spring Data Redis has no API for
  them.

## Consequences

- tracking-api is no longer the first limit. At 1,000 fixes a second on the laptop, it kept up, and 99.8% of the
  updates reached the map within 0.5 s of their fix's receipt (below). The target of 5,000 fixes a second is still
  not measured: at 2,000, the laptop itself ran out. The steps beyond move to the AWS run.
- The script uses the keys of many routes in one call, so Redis must run as one primary, not in cluster mode.
  ElastiCache with cluster mode disabled fits.
- Redis does nothing else while a script runs: 1.9 ms per call on average at 1,000 fixes a second, 72 ms at the
  longest.
- A batch that fails, with Redis down, is retried and then skipped by Spring Kafka's default error handler, as a
  single update was before. Each route's next update, seconds later, replaces it.
- One thread now sends every update to every browser. A browser that stops reading holds the others up until its
  write fails; before, it held up a thread per message instead. A queue per browser, with a browser that falls too
  far behind disconnected (the map loads the current state when it reconnects), would fix that. The load test
  connects no browsers, so none of this is measured.

## Runs on the same laptop, four hours after ADR 0020's

The same setup as ADR 0020's run: the same laptop, the same services with the same memory, one standby replica,
1 trace in 100, seed 1, and the trucks of each step started over a minute, each then driving for four. Only
tracking-api had changed. Other Docker projects were stopped for the runs.

### 1,000 trucks

The 150 s at full load: 15:33:20 to 15:35:50 UTC before, 19:26:49 to 19:29:19 UTC after.

| | Four calls per update (ADR 0020) | One script call per batch |
|---|---|---|
| Fixes received a second | 1,007 | 1,007 |
| Progress updates published to the map a second | 236 | 943 |
| tracking-api's largest lag on `route-progress` | 24,505 records | 26 |
| Updates on the map within 0.25 s / 0.5 s / 1 s of their fix's receipt | 0 / 0 / 0% | 96.1 / 99.8 / 100% |
| Longest | 148 s | under 1 s |
| tracking-api's CPU, share of the 8 cores | 3% | 2% |
| The laptop's CPU | 96% | 74% |
| Gatling requests failed, of 45,864 (p99) | 0 (135 ms) | 0 (69 ms) |

- tracking-api read `route-progress` as fast as the notifier and the history did, 944 records a second. The p99
  from a fix's receipt to the map was about 0.45 s, estimated inside its histogram bucket. In the first 20 s of
  the ramp, before the 150 s, one update took 6.5 s.
- The script ran 15.6 times a second, with 60 updates a call on average, in 1.9 ms a call: Redis spent 2.9% of its
  time on it. Of its 4,260 calls in the whole run, 39 took over 10 ms, the longest 72 ms. It was sent whole once,
  at the start, when Redis did not have it yet.

### 2,000 trucks

The laptop itself ran out. In the 89 s of full load measured (19:59:57 to 20:01:26 UTC):

- 2,192 fixes a second were received. The laptop's CPU was at 98% on average, and its swap grew from 3.1 to
  5.4 GB.
- tracking-streams read `gps-raw` at 1,087 fixes a second and fell up to 10,015 fixes behind; the history fell
  13,623 behind.
- tracking-api read `route-progress` at 1,131 records a second, as fast as the notifier (1,159), and its lag stayed
  at 233 records or under. The delay built up before it: 44% of the updates reached the map within 1 s of their
  fix's receipt, and 98.3% within 30 s.
- None of Gatling's 62,377 requests failed; the ingest API's p99 rose to 1.2 s on average, 2.5 s at worst.

The run's watchdog stopped it 2 min 39 s into full load, when the free disk fell below 3 GB, mostly to the swap.
The 3,000 step did not run. On this laptop, 1,000 trucks is the most that measures the services rather than the
laptop.
