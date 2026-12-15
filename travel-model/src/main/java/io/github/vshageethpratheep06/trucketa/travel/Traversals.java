package io.github.vshageethpratheep06.trucketa.travel;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Cuts one route's track into tile traversals: how long the truck took to cross each tile it drove through. Each
 * step between two consecutive fixes belongs to the tile of its midpoint, and steps in the same tile make one
 * traversal, measured from its first fix to its last. Red lights and traffic stay in: they are what makes a tile
 * slow. Left out:
 *
 * <ul>
 *   <li>time at a stop: delivering is not travelling, and ETAs add the planned dwell separately;</li>
 *   <li>waiting where the track starts and ends, at the depot: until the truck has left for good, and from when
 *       it is back for good;</li>
 *   <li>a multipath jump: a fix that adds more than {@link #SPIKE_M} to the path between its neighbours;</li>
 *   <li>a step across a silence longer than {@link #MAX_GAP}, or longer than {@link #MAX_SPEED_MPS} allows plus
 *       the GPS error of its two fixes: a bad fix the jump test missed;</li>
 *   <li>crossings shorter than {@link #MIN_METRES}, a tile's corner, which say little about its pace.</li>
 * </ul>
 *
 * <p>GPS error should not decide which steps are left out: a step dropped because noise made it look too fast
 * would shorten the crossings on both sides of it, and bias them slow.
 */
public final class Traversals {

    static final Duration MAX_GAP = Duration.ofSeconds(60);
    static final double MAX_SPEED_MPS = 35;
    /** What the GPS error of two fixes can add to the distance between them. */
    static final double GPS_SLACK_M = 50;
    static final double SPIKE_M = 60;
    static final double MIN_METRES = 100;
    /** Within this of where the track starts (or ends), the truck is still (or again) where it waited. */
    static final double PARKED_M = 40;
    /** Two fixes in a row this far from it, and the truck has left, whatever GPS error does. */
    static final double AWAY_M = 200;

    private Traversals() {
    }

    /**
     * @param track the route's fixes, each once, in device-time order
     * @param stops when the truck was at a stop, from arriving to leaving
     */
    public static List<Traversal> of(List<TrackPoint> track, List<TimeRange> stops, ZoneId zone) {
        List<TrackPoint> moving = withoutWaitAtEnds(withoutSpikes(track));
        List<Traversal> traversals = new ArrayList<>();
        Crossing crossing = null;
        for (int i = 0; i + 1 < moving.size(); i++) {
            TrackPoint a = moving.get(i);
            TrackPoint b = moving.get(i + 1);
            double seconds = Duration.between(a.time(), b.time()).toMillis() / 1000.0;
            boolean travel = seconds > 0 && seconds <= MAX_GAP.toSeconds()
                    && a.distanceTo(b) <= MAX_SPEED_MPS * seconds + GPS_SLACK_M
                    && stops.stream().noneMatch(stop -> stop.overlaps(a.time(), b.time()));
            if (!travel) {
                end(crossing, traversals, zone);
                crossing = null;
                continue;
            }
            Tile tile = Tile.of((a.lat() + b.lat()) / 2, (a.lon() + b.lon()) / 2);
            if (crossing != null && crossing.tile.equals(tile)) {
                crossing.last = b;
                crossing.seconds += seconds;
            } else {
                end(crossing, traversals, zone);
                crossing = new Crossing(tile, a, b, seconds);
            }
        }
        end(crossing, traversals, zone);
        return traversals;
    }

    private static void end(Crossing crossing, List<Traversal> traversals, ZoneId zone) {
        if (crossing == null) {
            return;
        }
        double metres = crossing.first.distanceTo(crossing.last);
        if (metres >= MIN_METRES) {
            traversals.add(new Traversal(crossing.tile, HourBucket.of(crossing.first.time(), zone),
                    crossing.seconds, metres));
        }
    }

    /** Drops each fix far off the line between its neighbours: a multipath jump, there and back. */
    static List<TrackPoint> withoutSpikes(List<TrackPoint> track) {
        if (track.size() < 3) {
            return track;
        }
        List<TrackPoint> kept = new ArrayList<>(track.size());
        kept.add(track.getFirst());
        for (int i = 1; i + 1 < track.size(); i++) {
            TrackPoint before = kept.getLast();
            TrackPoint fix = track.get(i);
            TrackPoint after = track.get(i + 1);
            if (before.distanceTo(fix) + fix.distanceTo(after) - before.distanceTo(after) <= SPIKE_M) {
                kept.add(fix);
            }
        }
        kept.add(track.getLast());
        return kept;
    }

    /**
     * The track from the last fix near where it starts, before the truck leaves for good, to the first fix near
     * where it ends, once the truck is back for good. Where it starts and ends is the median of three fixes, so
     * one bad fix cannot move it.
     */
    static List<TrackPoint> withoutWaitAtEnds(List<TrackPoint> track) {
        int n = track.size();
        if (n < 3) {
            return List.of();
        }
        TrackPoint start = median(track.subList(0, 3));
        TrackPoint end = median(track.subList(n - 3, n));

        int left = -1;
        for (int i = 0; i + 1 < n && left < 0; i++) {
            if (track.get(i).distanceTo(start) > AWAY_M && track.get(i + 1).distanceTo(start) > AWAY_M) {
                left = i;
            }
        }
        int back = -1;
        for (int i = n - 1; i > 0 && back < 0; i--) {
            if (track.get(i).distanceTo(end) > AWAY_M && track.get(i - 1).distanceTo(end) > AWAY_M) {
                back = i;
            }
        }
        if (left < 0 || back < 0) {
            return List.of(); // the truck never got away
        }
        int first = left;
        while (first > 0 && track.get(first).distanceTo(start) > PARKED_M) {
            first--;
        }
        int last = back;
        while (last < n - 1 && track.get(last).distanceTo(end) > PARKED_M) {
            last++;
        }
        return first < last ? track.subList(first, last + 1) : List.of();
    }

    private static TrackPoint median(List<TrackPoint> three) {
        double[] lats = three.stream().mapToDouble(TrackPoint::lat).sorted().toArray();
        double[] lons = three.stream().mapToDouble(TrackPoint::lon).sorted().toArray();
        return new TrackPoint(three.get(1).time(), lats[1], lons[1]);
    }

    private static final class Crossing {
        final Tile tile;
        final TrackPoint first;
        TrackPoint last;
        double seconds;

        Crossing(Tile tile, TrackPoint first, TrackPoint last, double seconds) {
            this.tile = tile;
            this.first = first;
            this.last = last;
            this.seconds = seconds;
        }
    }
}
