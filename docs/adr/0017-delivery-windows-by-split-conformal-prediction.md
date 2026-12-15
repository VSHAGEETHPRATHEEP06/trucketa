# 17. Delivery windows by split conformal prediction, per horizon, on the ETAs really shown

- Date: 2026-12-12
- Status: Accepted

## Context

ADR 0010 set the goal: a 90% delivery window should hold the real arrival about 90% of the time, and its coverage
is reported next to its width, against a naive baseline. Its plan for the window was to sum the travel-time
quantiles of the tiles ahead into an interval, then widen that by split conformal prediction. ADR 0015 built the
quantiles, and ADR 0016 made the history ETA right on average at every horizon. Two things were still open: what
to calibrate a window on, and where the past ETAs to calibrate on come from in production.

## Decision

**A window around the history ETA, by the ETA's own horizon.** Windows are calibrated by split conformal
prediction, one horizon bin at a time. An ETA's horizon is how far ahead it puts the stop. That is what is known
when the window is made. Grouping by the real time to arrival would not do: as ADR 0016 found, a truck that runs
late takes longer to get anywhere, so its errors would land in the far groups. Bins start at 0, 5, 10, 15, 20,
25, 30, 40, 50, 60 and 90 minutes. In each bin, the past errors (actual minus predicted arrival) are sorted. For a
90% window over n of them, the window runs from the ⌊0.05(n+1)⌋-th error to the ⌈0.95(n+1)⌉-th, added to the ETA.
If future ETAs miss the way past ones did, a window holds the arrival at least 90% of the time in every bin. At most
5% of arrivals come before it and at most 5% after it. Nothing is assumed about how the errors are distributed.

A bin with fewer than 200 past ETAs is pooled with the bins after it. Far bins that never get enough are pooled
with the last group that did. Pooled bins share one window, and the guarantee holds for the group as a whole. A
window never starts before the moment it is made.

**Calibrated on the ETAs that were really shown.** The history service now also keeps ETA snapshots from
`route-progress` in `eta_snapshot`, for 14 days like the rest. A snapshot is the first progress of each minute per
route: every stop still ahead, with its naive ETA, its history ETA and its window.

Each night, the travel-times job joins the last 7 days of snapshots with the first confirmed arrival at each stop.
That join is sound because a route id names one route on one day. Every ETA in those days was made by the model
published the night before. That model had never seen the day, so the errors are out of sample, as split conformal
prediction needs, without replaying anything.

The bins go on the `city` record of `segment-travel-times`, with the city's paces and the dwell ratio.
tracking-streams puts a window on every stop with a history ETA (`windowStart` and `windowEnd` in
`route-progress`), and the map gives the next stop's window. Each night the job also logs how the windows shown
in those 7 days did: the share that held their arrival, and the share of arrivals that came before or after them.

**Not the tiles' quantiles.** The evaluation tried ADR 0010's interval from the tiles' p10 and p90 paces, and it
was dropped. Calibrated by horizon, it comes close to the coverage, but its windows are wider. With one calibration
for all horizons, it is too narrow close in and too wide far ahead.

## Evaluation

`WindowEvaluationTest` uses the model the ETA evaluation builds from 840 training trips. 210 new trips in the week
after give 30,326 ETAs to calibrate on. 210 more trips in the week after that are tracked with the calibrated model,
as tracking-streams tracks them: 30,894 windows, one a minute for every stop still ahead, each checked against the
real arrival.

Share of arrivals inside the window · mean width in minutes, by how far ahead the window's own ETA put the stop:

| Window | Up to 15 min ahead | 15 to 30 min | Over 30 min | All |
|---|---:|---:|---:|---:|
| Naive ETA ± 15 min | 98.6% · 21.5 | 77.8% · 30.0 | 60.5% · 30.0 | 91.7% · 24.1 |
| Naive ETA, calibrated by horizon | 89.0% · 8.6 | 89.5% · 19.0 | 92.1% · 35.3 | 89.3% · 12.3 |
| History ETA, one calibration for all horizons | 96.5% · 7.2 | 87.1% · 7.6 | 71.5% · 7.6 | 89.1% · 7.4 |
| History ETA, tiles' p10 to p90 paces, one calibration | 82.3% · 4.6 | 95.9% · 13.7 | 99.1% · 24.6 | 89.5% · 11.0 |
| History ETA, tiles' p10 to p90 paces, by horizon | 90.0% · 4.5 | 88.9% · 8.8 | 86.4% · 12.1 | 89.0% · 7.2 |
| **History ETA, calibrated by horizon** | **89.6% · 4.1** | **88.4% · 8.0** | **86.2% · 11.0** | **88.6% · 6.5** |

- **A fixed ±15 minutes looks safe on average (92%), but it is not calibrated.** It holds only 61% of arrivals for
  stops more than 30 minutes ahead. Close in, it is 21.5 minutes wide, where a calibrated window around the same
  ETA needs 8.6.
- **One calibration for all horizons hides the same problem**: 96.5% close in, 71.5% far ahead. Coverage has to be
  checked per horizon, not only overall.
- **Calibrating by horizon brings every column near 90%, around either ETA. The better point ETA makes the windows
  narrower:** 6.5 minutes on average against 12.3 around the naive ETA, and 11.0 against 35.3 for stops more than
  30 minutes ahead.
- **This week came out 1.4 points under 90%**, and 3.8 points under for stops more than 30 minutes ahead. Arrivals
  came before the window 6.3% of the time and after it 5.1%.

**One week is not enough to judge coverage.** A trip's ETAs miss together, so a week of 210 trips says less than
its 30,000 windows suggest, and the number of trips with swapped stops changes from week to week. The test repeats
the calibration over eight pairs of weeks, each calibrated on one week and tested on the next. Share of arrivals
inside the window:

| | Up to 15 min ahead | 15 to 30 min | Over 30 min | All |
|---|---:|---:|---:|---:|
| Lowest week | 88.8% | 87.6% | 84.9% | 88.3% |
| Highest week | 91.1% | 93.0% | 93.8% | 92.1% |
| **All eight test weeks** | **89.8%** | **89.6%** | **89.2%** | **89.6%** |

Over the eight weeks together, 5.2% of arrivals came before the window and 5.2% after it, and windows were 7.0
minutes wide on average. That is the target, give or take half a point. Single weeks swing by about two points,
and the far column, whose bins have the fewest ETAs behind them, by up to five: 1,321 ETAs from 40 minutes, 483
from 50 and 261 from 60 in the first calibration week. The lowest week had 27 trips with swapped stops, after a
calibration week with 18; the highest had 22, after 27.

- **On trips with swapped stops, windows hold far fewer arrivals.** The windows are calibrated on all trips,
  including the one in ten or so where the driver swaps two stops. In the first test week, they held 92.7% of
  arrivals on trips in plan order, and 53.1% on the 23 trips with two stops swapped. A window cannot know that the
  driver will change the order.

These numbers replace the first ones in this ADR (91.5% in a single test week). Those came from trips seeded with
consecutive numbers. `java.util.Random` makes nearly the same first draw from consecutive seeds, and a trip's first
draw places its first stop: every first stop of the calibration week lay a fifth of the radius from the depot. The
evaluations now scramble each seed (SplitMix64) before using it.

## Alternatives considered

- **ADR 0010's interval from the tiles' quantiles,** widened by conformal prediction. Summing p10 and p90 paces
  along the path assumes every tile is slow at once, so the interval grows too fast with distance. Calibrated by
  horizon, the tiles add nothing that the horizon does not already say, at least in this simulation. There,
  traffic slows trucks by place and hour in a fixed pattern, and what varies (red lights, each truck's own speed)
  varies the same everywhere. With real roads, some of them far less predictable than others, the tiles' spread
  may still be worth trying as a scale for the window.
- **A normal approximation (ETA ± 1.645 standard deviations).** Errors are not symmetric: up to 5 minutes ahead, a
  window reaches 0.7 minutes before the ETA and 2.0 after it. Swapped stops give them a heavy tail. Conformal
  prediction needs no distribution.
- **Replaying past days in the job** to get ETAs to calibrate on. That needs the route plans, the tracking code in
  the job, and a model trained without those days; otherwise the errors are in sample and the windows too narrow.
  Keeping the ETAs that were shown gives exactly the out-of-sample errors, and lets the job score the windows that
  customers saw.
- **A snapshot per fix instead of per minute:** with a fix a second, 60 times the rows for the same calibration.
- **The shortest window instead of equal tails:** narrower when errors are skewed, but "at most 5% early, at most
  5% late" is easier to explain and to check.
- **Windows around the naive ETA as well:** possible (second row), but there is no reason to show a wider window
  around a worse ETA.

## Consequences

- Every contract change is an optional field with a default of null: `StopProgress.windowStart` and `windowEnd` in
  `route-progress`, and `SegmentTravelTimes.windows` on the `city` record. One Flyway migration in the history adds
  `eta_snapshot`.
- There are no windows, only point ETAs, until the last 7 days hold 200 history ETAs made before their stop was
  reached. At first the windows come from the few days since the history started keeping snapshots.
- The guarantee assumes the coming days look like the last 7. It is also calibrated on the ETAs of the last 7
  nights' models, and put around the ETAs of tonight's. Each model is built from 28 days, 27 of them the same as
  the night before's, so they should differ little. The evaluation used one model for both weeks and does not test
  this. A change in the city or the fleet reaches the windows within a week. The job's log line about the windows
  shown is where drift shows first.
- ETAs of one trip are not independent: a late truck is late at every horizon. Coverage holds on average over
  trips and weeks, but on one route all the windows can miss together, trips with swapped stops being the example,
  and one week can come out a couple of points under the target.
- The history now stores one row per stop still ahead, per route and minute. With 6 stops a trip and a fix every
  second, as in the evaluation, that is about one row for every 20 fixes: about 250 rows a second at the load
  test's 5,000 fixes a second. Routes with more stops store more. Old rows are deleted by day rather than dropped as
  partitions, which is fine at this size. If they grow, partition them like the fixes.
- Coverage is measured per ETA, once a minute, but a window moves with every fix. When to tell a customer that it
  has moved is the notifier's job ([ADR 0018](0018-notifications-by-tolerance-and-rate-limit.md)).
- All of this is measured in a simulated city. Deployed, the job would measure it on real arrivals every night,
  in the log line above.

## Update, 2026-12-13

The first end-to-end run of the calibration found no ETAs to calibrate on. The simulator named its routes
`R-<day>-<truck>-<trip>`, so an evening run reused the ids of a morning run on the same day, and the join took each
stop's first arrival, which was the morning's. Every ETA of the evening came after it, so none counted (0 of 233).
The simulator now puts the time its run started in the id: `R-<day>-<run>-<truck>-<trip>`. With that, the job
calibrated windows on 378 ETAs from one evening's trips, and the map showed them. The join itself still trusts
route ids: a source that reused them within a day would break it the same way.
