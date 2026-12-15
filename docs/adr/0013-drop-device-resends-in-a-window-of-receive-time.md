# 13. Drop device resends by `pingId`, in a window of receive time

- Date: 2026-12-12
- Status: Accepted

## Context

Devices upload at least once (ADR 0007). A device that does not get the 202 for an upload sends it again, and two
cases leave the same fix in `gps-raw` twice: the response was lost after Kafka had the batch, or the API returned
503 after part of the batch had been written. The fleet simulator does the same when a later chunk of its upload
fails.

Until now only a resend of a route's newest fix was ignored (`PositionTracker`). Any other copy was counted again:
in `pingCount` and `outOfOrderCount`, and as a late fix in arrival detection. The planned fix history, and the
travel-time quantiles built from it, would have counted it twice as well.

## Decision

- The first processor of the tracking topology, `drop-resent-fixes` (`ResendFilter`), drops a fix when another
  copy of it was received within `resend-window` (10 minutes by default). Both copies carry the same routeId key,
  so they reach the same partition and task (ADR 0004).
- A copy is a fix from the same truck with the same `pingId` **and the same device time**. Without the device
  time, a device that reuses ids, for example after a restart, would lose real fixes, which is worse than
  counting a copy twice.
- The ids are kept in a persistent window store, `fix-id-store` (RocksDB, with a changelog), at the time the
  ingest API received each fix, with the device time as the value. The store's retention is the window, so old
  ids expire a segment at a time, with no clean-up code.
- **The window runs on receive time, not device time.** The uploads most likely to fail half way and be resent
  are large backlogs, and their fixes can be far older than any window on device time: a backlog fix taken 40
  minutes ago and resent a minute later is a resend one minute old. Receive time also comes from our own servers,
  so one device whose clock runs ahead cannot shorten the window for every route on its partition.
- Under `exactly_once_v2` the store update commits in the same transaction as the outputs. After a crash, the
  restored store holds exactly the ids of the fixes whose effects were committed.
- Each copy dropped is counted by a Kafka Streams sensor, `resent-fixes-dropped-total`, which Spring Boot exports
  through Micrometer as `kafka.stream.processor.node.resent.fixes.dropped.total`.
- The trackers no longer look for resends. A copy received after the window is treated like any fix that is not
  newer than the position: counted, never applied.

## Alternatives considered

- **Deduplicate at the ingest API**, for example with `SET NX` in Redis before producing. That adds a store to the
  write path, and it cannot be atomic with the Kafka write: if the write fails after the id was stored, the
  device's retry is dropped and the fix is lost.
- **A window on device time**, with an exact lookup at the fix's device time. Simpler, but it misses resent
  backlogs, and a device clock running ahead shrinks the window for its whole partition.
- **A key-value store and a punctuator** that deletes old ids: more code for what the window store does by
  dropping whole segments.
- **Write the deduplicated fixes to a new topic**: a second copy of all GPS data, and one more hop for every fix.
  Worth it only once several consumers need deduplicated fixes and cannot be idempotent themselves.
- **Deduplicate in every consumer**: one rule and one store per consumer. The history writer needs an idempotent
  insert anyway, because a consumer that crashes after writing and before committing its offset writes again.

## Consequences

- A resend changes no count and no state. In `DeviceResendsTest`, 8 simulated trips whose devices resend 5% of
  their uploads (21,921 fixes, 1,026 copies) give exactly the same positions, progress and stop events as the same
  trips without the copies, and the metric counts all 1,026 copies.
- The store holds one entry per fix for the window: at the 5,000 fixes/s target, 3 million entries per 10
  minutes, spread over the partitions. Each fix also writes one changelog record. The changelog keeps the window
  plus one hour (`windowstore.changelog.additional.retention.ms`) instead of plus the default day, so at that
  rate a restore reads at most about 21 million records instead of 430 million.
- A resend later than the window gets through and is counted as a late fix. The window is configurable.
- `gps-raw` still holds the copies, so its other consumers (the fix history, ADR 0014) must be idempotent, as they
  have to be anyway.
- The simulator resends 1% of uploads by default (`resend-probability`), so local runs exercise this path. The
  arrival evaluation turns resends off, because arrival detection never sees them.
