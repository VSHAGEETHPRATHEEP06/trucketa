# 10. Calibrated delivery windows with split conformal prediction

- Date: 2026-12-11
- Status: Accepted

## Context

A delivery window is a promise. If a "90% window" contains the real arrival only 60% of the time, customers learn
to ignore it. Point ETAs with a fixed ±15 minutes are the common approach, and they are not calibrated.

## Decision

1. **Travel-time model:** from fix history in PostgreSQL, a nightly job computes travel-time quantiles per road
   segment and hour of week. The table is published to a compacted topic and joined in the Streams app as a
   `GlobalKTable`.
2. **Window per stop:** remaining segments to the stop, summed into a predicted interval.
3. **Calibration:** split conformal prediction. On held-out days, measure how far real arrivals fall outside the
   predicted intervals, and widen the intervals by the quantile of those errors that gives the target coverage.
4. **Report coverage**, the share of real arrivals inside their window, next to the width of the windows, against a
   naive baseline. Average error alone hides miscalibration.

## Consequences

- The method makes no assumption about the distribution of travel times, and its coverage guarantee holds as
  long as held-out days look like future days. Drift (new roads, seasons) is handled by recalibrating on recent
  days.
- Windows will be wider than a confident-looking point estimate. That is the honest trade-off, and the README
  will show both numbers.

## Update, 2026-12-12

Step 1 is built, as [ADR 0015](0015-travel-times-per-map-tile-and-hour.md) describes, with two changes from the
plan above. A segment is a map tile, not a road segment: the simulated trucks drive no roads, so there is nothing
to match fixes to. And there are 48 hour buckets, those of a weekday and of a weekend day, not the 168 hours of the
week: four weeks of history give each hour of the week only four days. Its point ETA beats the naive one at every
horizon on simulated trips. Steps 2 to 4 are next.

## Second update, 2026-12-12

Steps 2 to 4 are built, as [ADR 0017](0017-delivery-windows-by-split-conformal-prediction.md) describes, with one
change from the plan above. A window is not an interval summed from the tiles' quantiles. It is the history ETA
with an offset at each end, calibrated by split conformal prediction for each bin of how far ahead the ETA puts
the stop. The evaluation tried both. Summing p10 and p90 paces assumes every tile ahead is slow at once. With one
calibration, those intervals came out too narrow close in and too wide far ahead. Calibrated by horizon, they held
86.4% to 90.0% of arrivals at each horizon in the first test week, about as many as the history ETA's windows, but
were wider.

The held-out days are the last 7: the ETAs that were shown, against the real arrivals. On simulated trips, over
eight test weeks each calibrated on the week before, the 90% window held 89.6% of arrivals, and 89.2% to 89.8% at
each horizon, 7.0 minutes wide on average. Single weeks ranged from 88.3% to 92.1%. Naive ±15 minutes held 91.7%
of arrivals overall in the first test week, but only 60.5% of those more than 30 minutes ahead.
