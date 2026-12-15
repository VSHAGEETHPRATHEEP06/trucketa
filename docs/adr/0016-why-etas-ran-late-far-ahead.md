# 16. Why ETAs ran late far ahead: the measurement, time at stops, and stops out of order

- Date: 2026-12-12
- Status: Accepted

## Context

ADR 0015 found both ETAs running late for stops far ahead. For stops more than 30 minutes away, trucks got there
a median 13.2 minutes later than the naive ETA said, and 2.0 minutes later than the history ETA (`history-v1`)
said. It named dwells as a suspect but did not measure how much they explained.

The simulated trips in `fleet-model` are the ground truth. Three of their rules matter here:

- A truck stays at a stop for 0.75 to 1.5 times the planned dwell of 2 minutes, so 1.125 times on average. Both
  ETAs added the planned dwell as it was.
- On 10% of routes the driver visits two stops in the other order: 8 of the 70 test trips.
- There are 0.8 red lights per km, each up to a minute long.

## What was found

The diagnosis took three additions to the evaluation: the bias grouped by how far ahead the ETA itself put the
stop, the mean error split into time at stops and driving, and trips in plan order shown apart from trips with
swapped stops. The numbers in this section come from the evaluation as it was before any fix, so the history ETA
here is `history-v1`.

**1. More than half of the history ETA's lateness came from how it was measured.** The tables grouped ETAs by how
long before the truck's real arrival they were made. A truck that runs late takes longer to get anywhere, so its
ETAs land in the far columns. Grouped that way, even an ETA that is right on average looks late far ahead. A
reader of an ETA asks something else: when the ETA says 40 minutes, is the truck late on average? To answer
that, the ETAs have to be grouped by how far ahead they themselves put the stop. Over 30 minutes ahead,
`history-v1` was late by a median of 1.96 minutes grouped by the real arrival, and by 0.13 minutes grouped by its
own horizon. The naive ETA is late either way: its error is real.

**2. That 0.13 was two errors cancelling.** On the 62 trips driven in plan order, grouped by the ETA's own
horizon, trucks got to stops more than 30 minutes ahead 1.33 minutes later than `history-v1` said, on average.
On the 8 trips with swapped stops they got there 14.6 minutes earlier.

**3. On trips in plan order, the lateness was time at stops.** Of those 1.33 minutes, 0.92 came from stops on
the way taking longer than planned: 1.129 times the planned dwell in the test trips. Another 0.19 came from
trucks parked at a stop when the ETA was made. That was 20.7% of all ETAs. The ETA assumed such a truck left at
once, so every stop after it was late by what was left of the dwell. Driving added 0.21 minutes, with a median of
0.02.

**4. Progress froze when the driver swapped two stops.** Progress is matched only within a window ahead of the
last progress, so a road that doubles back cannot pull the truck onto the wrong leg. When a driver went to a
later stop first, every fix there was off route and outside that window, so progress stayed where the truck had
left the path for the rest of the trip. In one trace it stood at 1,894 m for 38 minutes. From a position left
that far behind, every stop ahead looked too far away, which is why trucks on those trips got there earlier than
the ETA said.

**5. Some departures were stamped late.** This one turned up after the first fixes, when the dwell ratio learned
from detected stop events (1.160) was compared with the simulator's truth (1.124). While the truck is within 100 m
of a stop, every stopped fix counted as more time at that stop, including a red light just down the road. In a
one-off check on 300 trips, 10% of visits had a red light in the first 140 m after the stop. Those visits came
out 38 s longer than they were on average, and the rest 0.8 s longer.

## Decision

- **Report the bias by the ETA's own horizon too, and check it.** The evaluation fails if the history ETA's median
  bias, grouped by its own horizon, is more than 30 s either way in any column. The absolute error is still
  grouped by the real horizon, as in ADR 0015, so the two ADRs compare.
- **Learn how much longer stops take than planned (`history-v2`).** Stop events now carry the plan's dwell
  (`plannedDwellSeconds`), and the history stores it. The nightly job sums, per day, the stop visits that
  departed: their count, the time they took, and the time they were planned to take. Over the same 28 days as the
  paces, the ratio of those two sums goes on the `city` record of `segment-travel-times` once there are at least
  20 visits. Until then, stops are taken to last as planned. The history ETA multiplies each planned dwell on the
  way by the ratio. It is a ratio of sums rather than a median of ratios, because the ETA adds dwells up, just as
  ADR 0015 takes a mean pace rather than a median.
- **Let a parked truck finish its dwell (`history-v2`).** `route-progress` now says when progress reached each
  stop (`reachedAt`). While the truck is within 60 m of the last stop it reached, the history ETA first waits out
  the rest of that stop's expected dwell. That is the planned dwell times the ratio, less the time since the truck
  got there, and never below zero. If the stop was already behind the truck at the route's first fix, nobody
  knows how long it has been there, so nothing is added.
- **Carry progress on from a later stop.** Progress moves on to a later stop when three things hold: the fix is
  more than 150 m off the path, the fix before it was off route too, and the fix is within 50 m of that stop. The
  stops before it count as passed. Only stops count, not any point of the path: a truck off its path crosses later
  legs all the time, and a stop is where it goes on purpose. Because the fix before must be off route too, one GPS
  jump from a truck on its path moves nothing.
- **Stamp a departure at the last stopped fix of the stay.** Only the dwell that confirmed the arrival counts as
  time at the stop. Once the truck has moved off (a fix above 3 m/s), stopping again inside 100 m does not count.
  This moves the `DEPARTED` time and its `dwellSeconds`. It also changes the time at stops that the job leaves out
  of tile traversals, and the dwell ratio.
- **The naive ETA stays as it was** (`naive-v1`), as the baseline. Of these changes it gets only the progress that
  no longer freezes.
- **The evaluation learns from what the job sees.** Its stop times and dwells now come from the production
  arrival detection run over the training trips, not from the simulator's truth. It fails if the learned ratio is
  more than 0.02 from the truth, a check that would have caught the late departures.

## Evaluation

`EtaEvaluationTest`, in the same simulated city as ADR 0015: 840 training trips over four weeks, then 70 test
trips. From 5,008 detected visits, the model learned that stops took 1.122 times their planned dwell. The
simulator's truth for those trips is 1.129; detected stays run about a second short, the time between two fixes.
There are 9,680 ETAs. Stops a driver skipped now count as passed and get no ETA.

Absolute error in minutes, median / p90, by how long before the truck's arrival the ETA was made:

| ETA | Up to 15 min ahead | 15 to 30 min | Over 30 min | All |
|---|---:|---:|---:|---:|
| Naive (`naive-v1`) | 2.5 / 5.5 | 7.4 / 11.8 | 13.4 / 20.5 | 4.8 / 13.0 |
| **History (`history-v2`)** | **0.7 / 2.6** | **1.8 / 5.2** | **2.8 / 6.2** | **1.2 / 4.7** |
| ... with planned dwells as planned | 0.8 / 2.7 | 2.0 / 5.4 | 3.2 / 6.9 | 1.3 / 5.0 |
| ... without the rest of the dwell | 0.8 / 3.0 | 1.9 / 5.4 | 2.9 / 6.4 | 1.3 / 4.9 |
| ... with neither (`history-v1`) | 0.8 / 3.0 | 2.1 / 5.6 | 3.3 / 7.2 | 1.4 / 5.2 |
| ... without the pace factor | 0.8 / 2.8 | 2.0 / 5.5 | 3.0 / 6.2 | 1.4 / 4.9 |
| ... with one pace per tile for all hours | 0.8 / 2.8 | 2.2 / 6.1 | 4.1 / 9.6 | 1.4 / 6.0 |

Median bias in minutes, actual minus predicted arrival, by how far ahead the ETA itself put the stop. Above zero,
trucks got there later than the ETA said:

| ETA | Up to 15 min ahead | 15 to 30 min | Over 30 min | All |
|---|---:|---:|---:|---:|
| Naive (`naive-v1`) | +3.5 | +9.6 | +12.2 | +4.7 |
| **History (`history-v2`)** | **+0.3** | **+0.4** | **−0.2** | **+0.3** |
| ... with planned dwells as planned | +0.4 | +1.0 | +0.8 | +0.6 |
| ... without the rest of the dwell | +0.5 | +0.6 | −0.0 | +0.5 |
| ... with neither (`history-v1`) | +0.6 | +1.2 | +0.9 | +0.7 |

Grouped by the real horizon, as ADR 0015 grouped them, the median bias over 30 minutes ahead is +13.4 for the
naive ETA, +2.4 for `history-v1` and +1.3 for `history-v2`.

Trips by order of the stops, all horizons together:

| Trips | ETAs | History: error, median / p90 | History: bias | Naive: error, median / p90 | Naive: bias |
|---|---:|---:|---:|---:|---:|
| In plan order (61) | 8,401 | 1.1 / 3.6 | +0.3 | 4.6 / 12.5 | +4.6 |
| Two stops swapped (9) | 1,279 | 4.1 / 11.0 | −0.0 | 5.9 / 15.1 | +5.4 |
| ... without carrying progress on from a later stop | 1,368 | 6.9 / 29.3 | −5.4 | 6.5 / 17.1 | +1.3 |

The last row is the same build with that one rule switched off. It fails the bias check: −1.1 minutes over 30
minutes ahead.

- For stops more than 30 minutes ahead, the history ETA is now right on average when grouped by its own horizon.
  Against `history-v1` in the same build, its median error there went from 3.3 to 2.8 minutes and its p90 from 7.2
  to 6.2. Overall it went from 1.4 / 5.2 to 1.2 / 4.7.
- The learned ratio removes most of the bias that dwells added: at 15 to 30 minutes ahead, from +1.0 to +0.4
  minutes. The rest of the dwell helps most close in, where it brings the p90 from 3.0 to 2.6 minutes.
- Carrying progress on from a later stop cuts the error on trips with swapped stops from 6.9 / 29.3 to 4.1 / 11.0
  minutes. Their p90 is still 11.0 minutes. A skipped stop gets no ETA, and ETAs made while the truck is off its
  path start from where it left it.
- Grouped by the real horizon, `history-v2` still looks 1.3 minutes late over 30 minutes ahead. That is the
  measurement effect from finding 1, not a bias in the ETA.

These numbers were measured again after the evaluations' seeds were scrambled
([ADR 0017](0017-delivery-windows-by-split-conformal-prediction.md) explains why), so they no longer compare
directly with ADR 0015's. The findings above were made on the earlier trips, with the code of the time.

## Alternatives considered

- **Only fix the measurement.** That would have made `history-v1` look right on average while two real errors
  cancelled out: dwells made it late on most trips, and frozen progress made it early on the rest.
- **A dwell per stop, customer, hour or truck.** Real dwells depend on all of these: a supermarket takes longer
  than a kiosk. The simulator's dwells do not, so there is nothing here to learn or to measure. A ratio per stop
  would also need 20 visits per stop. One ratio for the city is a start that real history can refine.
- **Carrying progress on from any point of the path, not only stops.** A truck off its path, on a detour or a
  one-way street, crosses later legs all the time and would jump ahead. `ProgressTrackerTest` has that case.
- **Following the driver's order.** This would give a skipped stop its ETA back once the truck has left the later
  one. It is not done here: the skipped stop counts as passed and has no ETA until it is delivered. Arrival
  detection still reports that delivery (ADR 0009).
- **A smaller departure radius instead of the dwell rule.** That would only move the problem: a red light inside
  the smaller radius would still count as time at the stop.

## Consequences

- `history-v2` replaces `history-v1` in `route-progress`. The field (`historyEta`) and the tracking API are the
  same.
- Every contract change is an optional field with a default of null, so old records still read:
  `StopProgress.reachedAt` in `route-progress`, `StopEvent.plannedDwellSeconds` in `stop-events`,
  `StopTracking.plannedDwellSeconds` in the arrival store, and `SegmentTravelTimes.dwell` in
  `segment-travel-times`. Two Flyway migrations add the columns: `stop_event.planned_dwell_seconds` in the
  history, and stop visits, dwell and planned dwell seconds in `travel_times.rollup`.
- Stop events written before this change have no planned dwell, so they are left out. A day is rolled up once,
  so days rolled up before the change count no visits. The ratio stays at 1 until the 28 days hold 20 visits
  from after the change.
- The ratio sees only stays long enough to be detected, at least 60 s. With real stops shorter than that, it
  would come out high. In the simulation, no stop is that short.
- A truck that moves in a yard at more than 3 m/s and parks again has its departure stamped at its first move.
- A skipped stop has no ETA until it is delivered.
- The rest of a dwell counts from when progress reached the stop. That can be a few seconds before the truck
  actually stopped.
- All of this is measured in a simulation where dwells are drawn the same way at every stop. The evaluation has
  to be rerun on real arrivals once there are some.
