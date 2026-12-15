# 18. Notifications: a new window only when the old one no longer holds, at most every 5 minutes

- Date: 2026-12-12
- Status: Accepted

## Context

Each stop now has a delivery window that is calibrated to hold the real arrival 9 times in 10 (ADR 0017). The
window moves with every fix, so a stop's window can change once a second, mostly by seconds. A customer cannot be
told every change. But if the customer is told only the first window, nothing warns them when the truck is held
up after that.

The roadmap asked for a notifier with a threshold, a rate limit and deduplication. ADR 0007 left deduplication to
the notifier: exactly-once stops at Kafka. Two questions follow. What should the customer of each stop be told,
and when? And how is each message shown once, however often Kafka delivers it?

## Decision

**Three kinds of message per stop.** The rules are plain Java (`Notifier`, in `notification-model`), so the
evaluation runs the same code as the app.

- **`WINDOW`:** the stop's first window, once the truck has driven part of its route. A truck still waiting at the
  depot does not start the clock.
- **`WINDOW_CHANGED`:** the window told stands while the current window stays within it, give or take the
  tolerance (5 minutes) at either end. Once the current window reaches further out, it is told. But it is told no
  sooner than the minimum interval (5 minutes of device time) after the stop's previous window. Until then the
  change waits, and it is told only if it still stands. The tolerance is always measured against the window told
  last. The current window has 5% of arrivals before it and 5% after it. So while it stays within 5 minutes of the
  window told, the truck is unlikely to come more than 5 minutes outside that window.
- **`ARRIVED`:** at the first confirmed arrival at the stop (`AT_STOP`, ADR 0009), never on approach. Nothing
  more is told for the stop after it.

Windows are told rounded out to whole minutes.

**A separate Kafka Streams app, `notifier`.** It reads `route-progress` and `stop-events`. Both are keyed by
routeId with the same partition count (ADR 0004), so a route's progress and its stop events reach the same task.
Two processors there share one state store: for each route, what the customer of each stop has been told
(`RouteNotifications`). The app writes to `notifications`, keyed by routeId and kept for 7 days.

- **Exactly-once (`exactly_once_v2`):** a message and the state that says it was sent are committed together, or
  neither is. The state changes only when a message is sent.
- **No clock:** each message carries the device time of the update behind it. Its record time is the same, and
  the rate limit counts device time. The same updates always give the same messages.
- **Forgetting:** once an hour of stream time, routes that have had no message for 36 hours of device time are
  dropped from the store.
- **First start:** a first start begins each partition at its first record from the last 15 minutes, by Kafka
  Streams' by-duration reset policy. Without that, a new deployment would tell customers a week of old windows and
  arrivals again. It is a starting point, not a filter: a record that reached the topic later than records from
  inside the 15 minutes, though its device time is older (a truck's backlog), is read and told too. Later starts go
  on from their committed offsets.

**Each message once, in layers.**

1. The stop's state: its first window and its arrival are told once each, so the same stop event delivered again
   tells nothing.
2. Exactly-once inside Streams: a crash between a message and its state cannot send the message twice.
3. Ids: a message's id is `routeId/stopId/kind/deviceTime`, the same whenever the same update causes it.
4. tracking-api stores each message in Redis under its id, only if the id is new (`HSETNX`), and pushes it to the
   map only then. A real sender (SMS, email, push) would use the same id as its idempotency key.

## Evaluation

`NotificationEvaluationTest` runs 840 trips: the 4 weeks after the window evaluation's calibration week, 5,040
stops. On 180 of them, the truck was held up once on its way to a stop, for 5 to 20 minutes. Nothing in the
history foresaw that: the windows were calibrated on a week without hold-ups. 643 stops came after a hold-up. On
81 trips the driver visited two stops in the other order. Each trip is tracked fix by fix as tracking-streams
tracks it. Its progress and stop events go through each policy's rules in the order they were made.

For each stop, the last window told before the truck got there is checked against when it really got there.
7 stops were never told a window before the truck got there, and are left out of those shares.

| Policy | Window messages per stop | Stops told 3 or more | Inside the last window told | More than 5 min outside it | After a hold-up: inside, more than 5 min out, messages per stop | Two stops swapped: inside, more than 5 min out | Last window's width, min | Windows told after the truck got there |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Every new window, as soon as it changes | 79.42 | 98.5% | 96.3% | 2.3% | 96.3%, 2.5%, 141.42 | 62.5%, 23.3% | 3.2 | 911 |
| The first window only | 1.00 | 0.0% | 79.9% | 9.2% | 10.0%, 62.7%, 1.00 | 60.8%, 15.8% | 9.0 | 0 |
| Tolerance 0, no limit | 15.35 | 80.7% | 96.2% | 2.3% | 95.0%, 3.3%, 40.93 | 63.1%, 21.7% | 6.4 | 106 |
| Tolerance 0, at most every 5 min | 3.74 | 58.9% | 92.7% | 2.0% | 76.0%, 3.1%, 7.52 | 59.6%, 18.8% | 6.1 | 39 |
| Tolerance 2 min, at most every 5 min | 2.08 | 24.5% | 91.3% | 2.1% | 68.9%, 3.1%, 5.32 | 59.6%, 19.8% | 7.8 | 16 |
| Tolerance 5 min, no limit | 1.59 | 12.6% | 87.3% | 1.9% | 57.2%, 3.1%, 4.46 | 60.2%, 17.9% | 8.5 | 7 |
| **Tolerance 5 min, at most every 5 min (the defaults)** | **1.48** | **11.8%** | **87.5%** | **1.9%** | **57.9%, 3.1%, 3.72** | **60.6%, 17.9%** | **8.4** | **7** |
| Tolerance 5 min, at most every 10 min | 1.33 | 8.8% | 86.8% | 2.1% | 52.6%, 4.7%, 2.90 | 60.2%, 18.1% | 8.4 | 5 |
| Tolerance 5 min, at most every 15 min | 1.25 | 6.0% | 85.3% | 3.0% | 42.9%, 11.2%, 2.47 | 57.7%, 18.1% | 8.4 | 4 |
| Tolerance 10 min, at most every 5 min | 1.20 | 4.9% | 83.7% | 3.5% | 41.4%, 16.0%, 2.40 | 59.4%, 16.9% | 8.8 | 2 |

- **Telling every new window means 79 messages per stop.** Its last window holds 96.3% of arrivals, more than
  90%, because it is made seconds before the arrival and rounded out to whole minutes.
- **Telling only the first window misses the hold-ups.** It held 79.9% of arrivals, and only 10.0% of those after
  a hold-up. At 62.7% of the stops after a hold-up, the truck came more than 5 minutes outside it.
- **The tolerance does most of the work.** With the tolerance alone, messages fell from 15.35 per stop to 1.59.
  The 5-minute limit then took them to 1.48 and changed nothing that the customer sees: 1.9% of stops more than 5
  minutes outside the last window, and 3.1% after a hold-up, with or without it.
- **Longer limits and wider tolerances start to cost.** A limit of 10 minutes leaves 4.7% of the stops after a
  hold-up more than 5 minutes out, and 15 minutes leaves 11.2%. A 10-minute tolerance leaves 16.0%.
- **With the defaults, 87.5% of arrivals fell inside the last window told, not 90%.** A window told stands until
  the current one moves more than 5 minutes away from it, so being within 5 minutes of it is the promise that the
  tolerance keeps. The truck came more than 5 minutes outside it at 1.9% of stops. Stops after a hold-up got 3.72
  window messages each: a truck that stands still for 20 minutes moves every window after it, by up to 20 minutes.
- **No policy helps when the driver swaps two stops:** 60.6% inside with the defaults, and 17.9% more than 5
  minutes out. As in ADR 0017, a window cannot know that the driver will change the order.
- **Windows told after the truck got there:** 7 with the defaults, at 6 stops. One came before the arrival was
  confirmed. The other 5 went to stops whose arrival was never confirmed.

**Arrivals.** `ARRIVED` is the same under every policy but the first, which tells windows only. 4,998 of the
5,040 stops were told, 4,965 of them correctly by ADR 0009's test: no more than 60 s before the truck parked, and
before it left. The median message came 60 s after the truck parked (p90 60 s), which is the dwell that confirms
it. 32 came more than 60 s before the truck parked. 12 of those were at the 643 stops after a hold-up (1.9%,
against 0.5% at the other stops). A truck held up for minutes near a later stop would meet the out-of-sequence
rule (stopped for 120 s within 75 m), but the evaluation does not check which of the 12 that was. One came after
the truck had left. 42 stops were never told, all on trips with two stops swapped: ADR 0009's misses.

## Alternatives considered

- **Every new window, or every change of the ETA:** 79 window messages per stop.
- **The first window only:** one message per stop, but it cannot warn of a hold-up after it.
- **A threshold on the ETA instead of the window:** not tried. The customer is told a window, and its ends already
  say how sure the ETA is, so the window is what is checked.
- **A rate limit on the wall clock:** messages would then depend on how fast the app runs. After an outage, a
  backlog would be squeezed through the limit, and a replay would not give the same messages.
- **An "approaching" message:** ADR 0009 found approach noisy (trucks drive past), and the window already says
  when to expect the truck.
- **The rules inside tracking-streams:** one app and one topic fewer. But what to tell customers is a product
  choice that will change more often than tracking. As its own app, the notifier can be changed, redeployed or
  reset without touching the tracking state. The cost is one more exactly-once commit, up to 100 ms by default,
  before the message is visible.
- **A store of ids sent in the notifier:** the stop state already makes each message unique, and exactly-once
  keeps the state and the messages together.

## Consequences

- New: `notification-model` (the rules), `streams-support` (Avro serdes, the health check and thread replacement
  that both Streams apps now share), the `notifier` app, the `notifications` topic (6 partitions, 7 days), and the
  Avro records `Notification` and `RouteNotifications`.
- tracking-api keeps the messages in Redis (`trucketa:notifications:<routeId>`, 36-hour TTL) and serves them at
  `GET /v1/routes/{id}/notifications`. They are also part of each route, and of the route streams as
  `notification` events. The map shows what the customer of each truck's next stop was told.
- Nothing reaches a real customer yet: there is no SMS, email or push gateway in the project. A sender would read
  `notifications`, use the id as its idempotency key, and drop messages whose device time is too old. That last
  point matters after an outage: the notifier catches up from its committed offsets and tells what it would have
  told at the time, late.
- On average, a customer gets 1.5 window messages and then the arrival; 11.8% get 3 windows or more.
- The notifier keeps a small record per active route, one entry per stop that has been told something, and drops
  it 36 hours after the route's last message.
- The settings are configuration (`trucketa.notifier.*`). A test keeps the defaults equal to the ones scored here.
- `TopologyTestDriver` does not apply reset policies, so the first-start lookback was checked end to end
  (2026-12-12). Started 18 minutes after the trucks, the notifier told none of the 15 arrivals before its starting
  points, and each of the 176 after them once. Two of those were older than the 15 minutes, by 24 and 44 seconds:
  arrivals from a truck's backlog that reached the topic after records from inside the 15 minutes. A sender that
  drops old messages, as above, would drop those too.
- All of this is measured on simulated trips, with one kind of surprise (a truck standing still for 5 to 20
  minutes). Real surprises, and what customers think of 1.5 messages a stop, are not measured.
