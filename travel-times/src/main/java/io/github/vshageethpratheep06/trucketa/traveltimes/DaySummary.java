package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.vshageethpratheep06.trucketa.travel.DwellTotals;
import io.github.vshageethpratheep06.trucketa.travel.HourBucket;
import io.github.vshageethpratheep06.trucketa.travel.PaceHistogram;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TimeRange;
import io.github.vshageethpratheep06.trucketa.travel.TrackPoint;
import io.github.vshageethpratheep06.trucketa.travel.Traversal;
import io.github.vshageethpratheep06.trucketa.travel.Traversals;

/**
 * One day's tile traversals, as a pace histogram per tile and hour bucket, and what they came from; and the day's
 * stop visits, against their planned dwell.
 */
final class DaySummary {

    private final ZoneId zone;
    private final Map<Tile, PaceHistogram[]> tiles = new HashMap<>();
    private int routes;
    private long fixes;
    private long traversals;
    private DwellTotals dwells = DwellTotals.NONE;

    DaySummary(ZoneId zone) {
        this.zone = zone;
    }

    /**
     * @param track one route's fixes of the day, each once, in device-time order
     * @param stops when its truck was at a stop
     */
    void add(List<TrackPoint> track, List<TimeRange> stops) {
        routes++;
        fixes += track.size();
        for (Traversal traversal : Traversals.of(track, stops, zone)) {
            tiles.computeIfAbsent(traversal.tile(), tile -> hours())[traversal.bucket()].add(traversal);
            traversals++;
        }
    }

    /** A departure from a stop: the whole time the truck was there, and the stop's planned dwell. */
    void addVisit(double dwellSeconds, double plannedDwellSeconds) {
        dwells = dwells.plus(dwellSeconds, plannedDwellSeconds);
    }

    /** An empty histogram for every hour bucket. */
    static PaceHistogram[] hours() {
        PaceHistogram[] hours = new PaceHistogram[HourBucket.COUNT];
        for (int b = 0; b < hours.length; b++) {
            hours[b] = new PaceHistogram();
        }
        return hours;
    }

    Map<Tile, PaceHistogram[]> tiles() {
        return Collections.unmodifiableMap(tiles);
    }

    int routes() {
        return routes;
    }

    long fixes() {
        return fixes;
    }

    long traversals() {
        return traversals;
    }

    DwellTotals dwells() {
        return dwells;
    }
}
