package io.github.vshageethpratheep06.trucketa.tracking.domain;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.tracking.domain.RouteGeometry.TileStretch;
import io.github.vshageethpratheep06.trucketa.travel.HourBucket;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimes;

/**
 * ETAs from segment travel-time history ({@value #MODEL}, ADR 0015 and ADR 0016). The rest of the path is walked
 * tile by tile, each at the pace trucks crossed that tile in the hour this truck will get there. The driving time is
 * scaled by the truck's pace factor: how much longer than the history it has taken over the stretches it has driven
 * on this route so far. The factor starts from a prior of {@value #PRIOR_SECONDS} seconds of driving at exactly the
 * history's pace, so a few minutes behind one bus do not swing it.
 *
 * <p>Each stop on the way adds its planned dwell times the history's {@link TravelTimes#dwellFactor() dwell factor}:
 * how much longer than planned stops have really taken. A truck parked at a stop first finishes its dwell there.
 */
public final class HistoryEta {

    public static final String MODEL = "history-v2";
    public static final double PRIOR_SECONDS = 600;
    static final double MIN_FACTOR = 0.5;
    static final double MAX_FACTOR = 2;

    private HistoryEta() {
    }

    /** How much slower than the history this truck drives: above 1 slower, below 1 faster. */
    public static double paceFactor(double drivenSeconds, double expectedSeconds, double priorSeconds) {
        return Math.clamp((drivenSeconds + priorSeconds) / (expectedSeconds + priorSeconds), MIN_FACTOR, MAX_FACTOR);
    }

    /**
     * Seconds to drive from {@code fromM} to {@code toM} along the path, setting off at {@code start}: each tile at
     * {@code factor} times the history's pace in the hour the truck gets there.
     */
    public static double seconds(RouteGeometry route, double fromM, double toM, Instant start, TravelTimes times,
                                 double factor) {
        return walk(route, fromM, toM, new Clock(start, times.zone()), times, factor);
    }

    /**
     * The ETA of every stop in visiting order, {@code null} for one already reached, for a truck {@code along}
     * metres along the path at {@code now} that sets off {@code waitSeconds} later.
     */
    public static List<Instant> etas(RouteGeometry route, double along, Instant now, double waitSeconds,
                                     TravelTimes times, double factor) {
        List<PlannedStop> stops = route.stops();
        Instant[] etas = new Instant[stops.size()];
        Clock clock = new Clock(now, times.zone());
        clock.advance(waitSeconds);
        double at = along;
        for (int i = 0; i < stops.size(); i++) {
            double stopAt = route.stopDistanceM(i);
            if (stopAt - along <= ProgressTracker.STOP_REACHED_M) {
                continue; // passed
            }
            walk(route, at, stopAt, clock, times, factor);
            at = stopAt;
            etas[i] = clock.now();
            clock.advance(dwellSeconds(stops.get(i), times));
        }
        return Arrays.asList(etas);
    }

    /** How long a truck is expected to stay at this stop: its planned dwell, as much longer as stops really take. */
    public static double dwellSeconds(PlannedStop stop, TravelTimes times) {
        return stop.getPlannedDwellSeconds() * times.dwellFactor();
    }

    private static double walk(RouteGeometry route, double fromM, double toM, Clock clock, TravelTimes times,
                               double factor) {
        double total = 0;
        for (TileStretch stretch : route.tileStretches()) {
            if (stretch.fromM() >= toM) {
                break;
            }
            double metres = Math.min(toM, stretch.toM()) - Math.max(fromM, stretch.fromM());
            if (metres > 0) {
                double seconds = factor * times.pace(stretch.tile(), clock.bucket()).seconds(metres);
                clock.advance(seconds);
                total += seconds;
            }
        }
        return total;
    }

    /** Time on the walk, and its hour bucket, worked out again only when the walk reaches the next hour. */
    private static final class Clock {
        private final Instant start;
        private final ZoneId zone;
        private double elapsed;
        private int bucket = -1;
        private Instant bucketEnds;

        Clock(Instant start, ZoneId zone) {
            this.start = start;
            this.zone = zone;
        }

        Instant now() {
            return start.plusMillis(Math.round(elapsed * 1000));
        }

        void advance(double seconds) {
            elapsed += seconds;
        }

        int bucket() {
            Instant now = now();
            if (bucket < 0 || !now.isBefore(bucketEnds)) {
                bucket = HourBucket.of(now, zone);
                ZonedDateTime local = now.atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1);
                bucketEnds = local.toInstant();
            }
            return bucket;
        }
    }
}
