# 4. Key every tracking topic by routeId

- Date: 2026-12-11
- Status: Accepted

## Context

All tracking logic is per route: a truck's position, its progress through the day's stops, and the ETA for each
stop. Fixes for one route must be processed in order, by one task. Candidate keys: `truckId`, `routeId`, `stopId`.

## Decision

`gps-raw`, `route-positions` and the planned `route-plans`, `eta-events` and `stop-events` are keyed by
`routeId`, with the same partition count, so they are co-partitioned.

- Ordering per route is guaranteed by Kafka (one partition per key).
- Joins between route plans and positions need no repartition topic.
- A truck drives one route at a time, so `routeId` loses nothing over `truckId` and matches what customers ask
  about ("my delivery").

## Consequences

- The partition count is the ceiling on Streams instances. Locally it is 6; for the load test it will be set
  from the target throughput, with headroom, because adding partitions later moves keys between partitions.
- Hot keys are not a risk: one route produces about one fix per second.
- If a truck switches routes mid-day, its fixes move to another key. The simulator does not do this yet.
