package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.travel.TimeRange;

/**
 * When each route's truck was at its stops, from the stop events the history service keeps: from {@code AT_STOP},
 * when the truck stopped there, to {@code DEPARTED}, its last stopped fix there. A visit with no departure lasts
 * until further notice. Time at a stop is delivering, not travelling, so it is left out of travel times.
 */
final class StopVisits {

    /** A stop-state change, as stored. */
    record Change(String routeId, String stopId, String state, Instant time) {
    }

    private StopVisits() {
    }

    /**
     * @param changes in time order; states other than {@code AT_STOP} and {@code DEPARTED} are ignored
     * @return each route's visits
     */
    static Map<String, List<TimeRange>> of(List<Change> changes) {
        Map<String, List<TimeRange>> visits = new HashMap<>();
        Map<String, Map<String, Instant>> stopped = new HashMap<>(); // route, then stop: when the truck stopped there
        for (Change change : changes) {
            Map<String, Instant> atStops = stopped.computeIfAbsent(change.routeId(), route -> new HashMap<>());
            if (change.state().equals(StopState.AT_STOP.name())) {
                atStops.putIfAbsent(change.stopId(), change.time());
            } else if (change.state().equals(StopState.DEPARTED.name())) {
                Instant from = atStops.remove(change.stopId());
                if (from != null && !change.time().isBefore(from)) {
                    visits.computeIfAbsent(change.routeId(), route -> new ArrayList<>())
                            .add(new TimeRange(from, change.time()));
                }
            }
        }
        stopped.forEach((route, atStops) -> atStops.values().forEach(from ->
                visits.computeIfAbsent(route, r -> new ArrayList<>()).add(new TimeRange(from, Instant.MAX))));
        return visits;
    }
}
