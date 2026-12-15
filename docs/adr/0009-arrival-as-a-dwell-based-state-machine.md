# 9. Arrival detection as a dwell-based state machine

- Date: 2026-12-11
- Status: Accepted

## Context

A naive rule ("the fix is inside the stop's geofence, so the truck has arrived") fires on GPS jitter near the
stop, on trucks driving past, and on trucks waiting at a traffic light next to the customer. False "Arrived"
alerts are one of the two complaints this project exists to fix.

## Decision

`ArrivalTracker` runs in the Streams app. It gets every fix joined with its route's plan and keeps one state per
route in a state store. Per stop:

`EN_ROUTE → APPROACHING → AT_STOP → DEPARTED`

- **APPROACHING:** a fix within 500 m of the stop. Back to EN_ROUTE beyond 750 m if the truck drove past.
- **AT_STOP:** the truck has been stopped for 60 s, over at least 5 fixes, at an average position within 75 m of
  the stop. Stopped means a device speed of at most 1 m/s; a speed above 3 m/s ends the stop. A fix more than
  50 m from the average is a GPS jump: it is left out of the average and does not end the stop. The stop
  belongs to the truck, not to a stop, so one dwell can confirm two stops at the same address.
- **Out of sequence:** a stop that is not next in the plan needs 120 s. The next stop is the first one not yet
  arrived at, or the first one after the furthest stop arrived at. Drivers do swap stops, but a red light
  beside a later customer is more common.
- **DEPARTED:** two moving fixes in a row more than 100 m from the stop, or a confirmed arrival at another stop
  out of reach.
- **Event time:** fixes are applied in device-time order. After a silence of more than 10 s, fixes are held
  until the device's backlog has filled the silence, or until 30 s of newer data has arrived without it. If the
  signal is lost again before then, the wait starts over from the fix that ends the new silence. A fix older than
  one already applied is only counted.
- Every transition goes to `stop-events` with its evidence: when it happened, when it was confirmed, the dwell,
  the fix count, the distance, and whether it was out of sequence or from a backlog. Only AT_STOP is a confirmed
  arrival. `tracking-api` folds the events into one status per stop and pushes changes to the map.
- The thresholds are configuration (`trucketa.tracking.arrivals.*`).

## Measurement

`ArrivalEvaluationTest` runs 300 seeded simulated trips of 6 stops (1,800 deliveries) through each rule. It
feeds the fixes in the order they reach the platform and scores every "arrived" alert against the simulator's
true visits. The simulator adds the hazards the rules have to survive:

- GPS noise and jumps;
- parking up to 35 m from the stop's geocode;
- red lights, some right beside a later stop that lies on the way;
- two stops swapped on 10% of trips;
- signal loss with late backlogs, also while parked.

An alert is correct if it names a stop the truck parked at, no more than 60 s before it parked and no later than
when it left. Any other alert is false. A visit without a correct alert is missed.

| Rule | False alerts per 100 stops | Missed stops | Alert delay after parking, median / p90 |
|---|---:|---:|---:|
| Naive geofence, 75 m | 263.3 | 0.4% | −7 s / −4 s |
| Naive geofence, 75 m, first entry only | 23.7 | 23.7% | −7 s / −4 s |
| Geofence, 75 m, inside for 60 s | 5.6 | 9.0% | 55 s / 120 s |
| **Dwell rules (these defaults)** | **0.3** | **1.0%** | **60 s / 120 s** |
| ... without the longer dwell out of sequence | 4.2 | 4.2% | 60 s / 117 s |
| ... without holding fixes for a backlog | 0.6 | 15.2% | 60 s / 89 s |
| ... with dwells of 30 s and 60 s | 4.7 | 4.7% | 30 s / 60 s |
| ... with dwells of 90 s and 180 s | 0.1 | 5.7% | 90 s / 119 s |

The naive geofence fires again each time jitter takes the truck out and back in, and it fires at every stop the
truck passes. Firing once per stop stops the repeats, but a pass-by then uses up the stop and its real visit is
missed. A 60 s timer still fired 101 times while the truck waited near a stop it was not visiting, and each of
those alerts used up its stop. The test also writes the full table, with 25, 50 and 100 m geofences and arrival time
errors, to `tracking-streams/target/arrival-evaluation.md`.

What the default rules still get wrong:

- **6 false alerts.** In each case the truck was parked at one stop and also within 75 m of another, so one
  dwell confirmed both. That is right if the driver walks to both, but minutes early if the driver moves the
  truck. Each early alert also uses up its stop, so the real visit counts as missed.
- **12 other misses, all on the 37 trips with two stops swapped.** In 11, the stop visited out of order was left
  in under 120 s. In 1, such an unconfirmed stop stayed next in the plan, so the stop after it needed 120 s too.
  A short stop beside a skipped customer looks the same as a red light beside a pass-by, so this is left as it
  is.

The first run of the evaluation found a bug: when a driver swapped two stops, the one they went back for was
also treated as out of sequence. Counting the first stop not yet arrived at as next removed 3 of 23 misses and
added no false alert.

## Consequences

- An arrival is confirmed 60 s after the truck stops, where the naive rule fires 7 s before it stops. That delay
  is the price of not being wrong. The arrival time reported is still the moment the truck stopped (median error
  0 s, against 7 s for the naive rule).
- Each extra rule pays for itself. Without the longer dwell out of sequence, false alerts rise from 0.3 to 4.2
  per 100 stops. Without holding fixes for a backlog, misses rise from 1.0% to 15.2%.
- These numbers come from a simulator whose hazards were modelled for this project. They show how the rules
  behave, not how accurate they are in the field. Real red-light and delivery durations decide the dwell
  thresholds, so they must be measured on real fixes before these defaults are trusted.
- Held fixes are released only when newer fixes arrive. If a backlog comes at the very end of a route with no
  fix after it, its stop waits for the device's next fix.

## Update, 2026-12-12

A departure is now stamped at the last stopped fix of the dwell that confirmed the arrival. Before, any stopped
fix within 100 m of the stop counted as more time there. So on the 10% of visits with a red light just past the
stop, the stay came out 38 s longer than it was, on average
([ADR 0016](0016-why-etas-ran-late-far-ahead.md)). Arrivals are detected as before, so that change left the
numbers above as they were.

## Second update, 2026-12-12

The numbers above were measured again, on new trips. The first ones came from trips seeded with consecutive
numbers, and `java.util.Random` makes nearly the same first draw from consecutive seeds, so every trip's first
stop lay about the same distance from the depot. The evaluations now scramble each seed
([ADR 0017](0017-delivery-windows-by-split-conformal-prediction.md)).

The new trips found a bug in holding fixes for a backlog. A device came back for one upload as the truck parked,
then lost its signal again for the whole stay, and uploaded the stay only after the truck had left. The wait for
the first backlog was timed from the first return, so the fix that ended the second silence, 161 s later, was
applied at once, and the stay's backlog behind it arrived too late to count. Now the wait starts over from the fix
that ends the new silence. That removed 3 of 21 misses: 2 such stays, and 1 stop after one of them that then
needed the longer dwell. It added no false alert. `ArrivalTrackerTest` has both cases: a second loss whose backlog
comes, and two losses whose backlogs never do, which are still held for no more than 30 s after the first return.
