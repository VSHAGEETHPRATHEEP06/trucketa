# 5. Event time from the device clock; late fixes never move a truck backwards

- Date: 2026-12-11
- Status: Accepted

## Context

GPS units lose signal in tunnels, basements and rural areas. When the signal returns, they send the live fix
first and upload the backlog afterwards. Kafka therefore receives fixes out of order, sometimes minutes late.
If processing used arrival time, a backlog upload would drag the truck back along its route and make the ETA jump.

## Decision

- Every fix carries `deviceTime`. A `TimestampExtractor` makes it the record timestamp, so all windows, joins and
  grace periods in the topology run on event time.
- The latest position of a route is the fix with the greatest `deviceTime`. An older fix is counted
  (`outOfOrderCount`) but does not change the position. Device resends are dropped before this
  ([ADR 0013](0013-drop-device-resends-in-a-window-of-receive-time.md)).
- The ingest API rejects fixes more than 2 minutes ahead of server time (`max-clock-skew`), so a device with a
  bad clock cannot pin a route's event time in the future.
- `receivedTime` is kept as well, to measure lateness and end-to-end lag.

## Consequences

- Late fixes still carry information (the path between two points, dwell evidence). Arrival detection and
  history will use them; only the "current position" ignores them.
- Windowed logic added later needs an explicit grace period, chosen from the measured lateness distribution.
- Device clocks are trusted within the skew limit. GPS time is usually accurate, but a device reporting
  timestamps far in the past would look like an endless backlog; a lower bound is a planned check.
