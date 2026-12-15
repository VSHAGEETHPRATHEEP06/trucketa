# 15. Travel times per map tile and hour, built nightly and read as a global table

- Date: 2026-12-12
- Status: Accepted

## Context

The naive ETA divides the distance left by the truck's recent speed. It knows nothing about the road ahead: the
congested centre, the rush hours, the red lights. ADR 0010 plans delivery windows built from travel-time history
per road segment and hour, made nightly from the fix history (ADR 0014) and joined in tracking-streams as a
`GlobalKTable`. Before windows can be calibrated, that history has to give a better point ETA than the naive one.

To settle:

- What a segment is. Real fixes lie near roads, and assigning them to roads needs a road network and map
  matching. The simulated trucks drive straight lines between stops, with no roads at all.
- Which hours to keep apart. Four weeks of history give each hour of the week four days.
- How the history gets from PostgreSQL to every tracking-streams instance, and how a new build replaces the old
  without a reader ever seeing part of each.
- How much a truck's own pace on this route should count against the history.
- How to tell whether any of it helps. With simulated trucks, the true arrival at every stop is known.

## Decision

**Segments are map tiles.** A segment is a zoom-16 Web Mercator tile, as in any web map's tile URLs
(`16/47306/31503`): about 600 m across in Colombo. A route's remaining path is cut into the tiles it runs through,
sampled every 20 m. There is no road network and no map matching.

**Traversals.** In a route's track, each step between two fixes belongs to the tile of its midpoint, and the steps
in one tile make one traversal: the time from its first fix to its last, over the straight line between them. Red
lights and traffic stay in, since they are what makes a tile slow. Left out:

- time at a stop, from `AT_STOP` to `DEPARTED` in `stop-events`;
- waiting at the depot before leaving and after coming back;
- a fix thrown more than 60 m off the line between its neighbours;
- a step across more than 60 s of silence, or faster than 35 m/s with 50 m allowed for GPS error;
- a traversal shorter than 100 m.

No rule may drop a step for GPS noise alone: that would shorten the traversals on both sides of it and bias them
slow. `TraversalsTest` checks that a simulated drive with GPS noise and jumps gives its true pace within 2%.

**48 hour buckets:** the 24 hours of a weekday (Monday to Friday pooled), and the 24 hours of a weekend day, in
local time.

**Pace histograms.** Paces in seconds per kilometre are counted in 64 bins, log-spaced from 20 to 3,600 s/km,
with the total time and distance for the mean. Histograms add up, so each day is summarised once and a model sums
the days it uses. ETAs add up the mean, total time over total distance. The quantiles are there for the windows.

**A nightly job, `travel-times`.** It runs once and exits:

1. It rolls up each day of the last 28 (local days) that has not been rolled up since its late uploads were in,
   3 hours after midnight. The day's fixes, streamed route by route, and its stop events become one histogram per
   tile and hour bucket in the job's own schema, `travel_times`. A day is replaced whole, in one transaction, so
   a second run changes nothing. A day is never replaced by a rollup of fewer fixes, since the history service
   drops fixes after 14 days. Summaries are kept for 56 days.
2. It builds the model from those 28 days. A tile's pace in an hour bucket is its own if at least 20 traversals
   are behind it. Otherwise it is the tile's pace over all hours, scaled by how much slower the whole city is in
   that hour. A tile with fewer than 20 traversals in all gets the city's pace for that hour.
3. It publishes the model to `segment-travel-times`, a compacted topic with one partition, keyed by segment. It
   writes one record per tile with history of its own, then a `city` record, all in one Kafka transaction and
   all carrying the build's version. A record is 48 hours of five numbers, under 2 KB.

**A global table in tracking-streams.** Every instance reads the whole topic into a local store. The reader takes
the current build from the `city` record and ignores tile records of any other build. Records from one partition
are applied in order, so once a build's city record is in the store, all its tiles are too. A tile record left
over from an older build gives the city's pace. Paces are cached until the build changes.

**History ETA (`history-v1`).** For every stop ahead, the remaining path is walked tile by tile, each tile at its
pace in the hour the truck will get there, and the planned dwell at each stop on the way is added. The driving
time is multiplied by the truck's pace factor: how much longer than the history this truck has taken on this
route so far, (driven + 600 s) / (expected + 600 s), kept between 0.5 and 2.

- The 600 s is a prior: ten minutes at exactly the history's pace, so that a few minutes behind a bus do not
  swing the factor.
- Time counts as driving only between two fixes at most 60 s apart, both more than 60 m in a straight line from
  the depot and from every stop, on route, before the route is completed. A truck parked at a stop is not slow.
- `route-progress` carries both ETAs per stop, with `drivenSeconds`, `expectedDrivenSeconds` and the build's
  version. Until a build is published, `historyEta` is null. The map shows the history ETA when there is one,
  and the naive ETA beside it.

**Matching takes the earliest point within 25 m.** The evaluation found progress running ahead of the truck where
the path doubles back on itself, as it does at a stop beside the road to an earlier one. A fix that GPS error put
nearer the leg after the stop than the leg the truck was on moved progress 100 to 150 m past the stop before the
truck got there. A fix now goes to the earliest point along the path within 25 m of the nearest point. This
applies to all progress, the naive ETA included. The arrival evaluation (ADR 0009) gives the same numbers as
before.

## Evaluation

`EtaEvaluationTest` is seeded and runs in a few seconds. Its simulated city has congestion around the depot, which
stands for the centre: trucks drive up to 30% slower near it, and up to 60% slower in weekday rush hours (07:00 to
09:30 and 16:30 to 19:00). That comes on top of red lights, GPS noise and jumps, and signal loss.

- **Training:** 840 trips over four weeks (30 a day, leaving between 06:00 and 18:00) build the model: 25,095
  traversals, and 73 tiles with history of their own. The evaluation takes the times at stops from the
  simulation's ground truth; the job takes them from detected stop events.
- **Test:** 70 trips in the week after (median 50 min, 6 stops each). Every fix goes through `ProgressTracker`, as
  in tracking-streams. Once a minute, the ETA of every stop still ahead is compared with when the truck really got
  there: 9,997 ETAs.

Absolute error in minutes, median / p90, by how long before the truck's arrival the ETA was made:

| ETA | Up to 15 min ahead | 15 to 30 min | Over 30 min | All |
|---|---:|---:|---:|---:|
| Naive (`naive-v1`) | 2.4 / 6.0 | 7.3 / 11.7 | 13.2 / 22.2 | 4.9 / 13.9 |
| **History (`history-v1`)** | **0.8 / 3.3** | **1.9 / 5.7** | **3.3 / 8.4** | **1.3 / 6.0** |
| ... without the pace factor | 0.9 / 3.3 | 1.9 / 6.1 | 3.6 / 9.4 | 1.3 / 6.6 |
| ... with one pace per tile for all hours | 0.9 / 3.5 | 2.3 / 6.3 | 4.5 / 11.2 | 1.6 / 7.5 |
| ... with a prior of 300 s | 0.8 / 3.3 | 1.9 / 5.7 | 3.4 / 8.3 | 1.4 / 6.0 |
| ... with a prior of 1,200 s | 0.8 / 3.2 | 1.8 / 5.8 | 3.1 / 8.5 | 1.3 / 6.2 |

Median bias, actual minus predicted arrival, in minutes: naive +2.1, +7.1 and +13.2 by horizon (+4.5 in all);
history +0.2, +0.9 and +2.0 (+0.5 in all). Above zero, trucks got there later than the ETA said.

- The history ETA cuts the median error by two thirds to three quarters, depending on the horizon, and the p90 by
  45 to 62%.
- The hour buckets matter most for stops far ahead: without them, the median error over 30 min ahead goes from
  3.3 to 4.5 minutes.
- The pace factor helps a little, far ahead: 3.6 to 3.3 minutes median, 9.4 to 8.4 at p90.
- The prior was set at 600 s before the evaluation was run. Halving or doubling it moves no number by more than
  0.2 minutes.

## Alternatives considered

- **Road segments from OpenStreetMap, with map matching** (OSRM, Valhalla or GraphHopper): the right unit for real
  trucks. Each road and direction would get its own pace, where a tile mixes a main road with its side streets
  and both directions. But it means a road network and a matching service to run, and the simulated trucks drive
  no roads, so the evaluation could not show the difference. A segment id is a string, so road segments can
  replace tiles without changing the topic.
- **H3 hexagons:** all neighbours at the same distance, but one more library for no gain here. Tiles are what maps
  already use.
- **168 hour-of-week buckets:** four weeks give each hour of the week four days; pooling the weekdays gives twenty.
  Worth trying with more history.
- **A learned model,** such as gradient boosting on time, place and truck: perhaps more accurate, but harder to
  explain, to publish as a table, and to calibrate.
- **Travel times computed in the stream:** windowed aggregations in Kafka Streams would keep them fresh. But
  changing a rule would mean replaying weeks of `gps-raw`, which Kafka keeps for 7 days. The job reprocesses
  stored history instead.
- **Querying PostgreSQL from tracking-streams:** a database call per fix, and tracking would depend on the
  database being up. The global table is local and outlives a database outage.
- **Tombstones for tiles that drop out of a build:** not needed, since readers ignore other builds' tiles. The
  topic holds at most one record per tile ever driven.

## Consequences

- A history ETA is only as good as the history. These numbers come from a simulated city whose traffic is a smooth
  function of place and time. Real traffic is messier, and the same evaluation has to be run on real arrivals
  once there are some (the history keeps them).
- Both ETAs still run late far ahead: the history ETA by a median 2.0 minutes for stops more than 30 minutes away.
  In the simulation, a dwell lasts 0.75 to 1.5 times the planned dwell, which ETAs add as planned. How much of
  the bias that explains has not been measured yet.
- tracking-streams needs `segment-travel-times` to exist before it starts; `kafka-init` creates it. Every instance
  holds the whole table, and restores it from the topic.
- The job has to run at least once every 14 days, or days of fixes are dropped before they are rolled up.
- Days are local days, so a route that runs past midnight is cut in two there.
- With `TRAVEL_TIMES_INCLUDE_TODAY=true` the job also rolls up today so far, for a demo. Today is rolled up again
  on every run.
- This is the point-ETA half of ADR 0010. The quantiles are published, and calibrated windows build on them next.

## Update, 2026-12-12

[ADR 0016](0016-why-etas-ran-late-far-ahead.md) found why both ETAs ran late far ahead. More than half of the
history ETA's lateness came from grouping the ETAs by the real horizon, as the tables above do. The rest came
from stops taking longer than planned and from trucks parked at a stop. Trips with swapped stops, whose progress
froze, hid part of it. The history ETA is now `history-v2`. The numbers above are `history-v1` as it was measured
then; ADR 0016 has the current ones.

## Second update, 2026-12-12

The trips above were seeded with consecutive numbers, and `java.util.Random` makes nearly the same first draw from
consecutive seeds: every trip's first stop lay about the same distance from the depot. The evaluations now
scramble their seeds ([ADR 0017](0017-delivery-windows-by-split-conformal-prediction.md)). Measured again with
today's model (`history-v2`, in ADR 0016), the hour buckets still matter most far ahead: without them, the median
error over 30 minutes ahead goes from 2.8 to 4.1 minutes. The pace factor still helps a little there, 3.0 to 2.8
minutes median, with the same p90. The priors of 300 s and 1,200 s were not tried again.
