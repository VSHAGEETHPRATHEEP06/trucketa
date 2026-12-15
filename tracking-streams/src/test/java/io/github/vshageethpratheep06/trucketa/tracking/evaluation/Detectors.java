package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RouteArrivals;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Fix;

/**
 * The rules being compared. Each sees one route's fixes in the order they arrive, and says "arrived" when it
 * decides.
 */
final class Detectors {

    /**
     * An "arrived" alert.
     *
     * @param claimed  device time at which the alert says the truck is at the stop
     * @param reported the arrival time the alert reports
     */
    record Alert(String stopId, Instant claimed, Instant reported) {
    }

    interface Detector {
        List<Alert> accept(Fix fix);
    }

    record Named(String name, Function<RoutePlan, Detector> forRoute) {
    }

    private Detectors() {
    }

    /** The rule this project replaces: a fix inside the stop's radius means arrived; leaving and coming back, again. */
    static Named naiveGeofence(double radiusM) {
        return new Named("Naive geofence, %.0f m".formatted(radiusM), plan -> {
            List<PlannedStop> stops = plan.getStops();
            Set<String> inside = new HashSet<>();
            return fix -> {
                List<Alert> alerts = new ArrayList<>();
                for (PlannedStop stop : stops) {
                    if (distanceM(fix, stop) <= radiusM) {
                        if (inside.add(stop.getStopId())) {
                            alerts.add(new Alert(stop.getStopId(), fix.deviceTime(), fix.deviceTime()));
                        }
                    } else {
                        inside.remove(stop.getStopId());
                    }
                }
                return alerts;
            };
        });
    }

    /** The same, but once per stop: the first fix inside the radius. It cannot repeat itself, only be early. */
    static Named firstEntryGeofence(double radiusM) {
        return new Named("Naive geofence, %.0f m, first entry only".formatted(radiusM), plan -> {
            List<PlannedStop> stops = plan.getStops();
            Set<String> alerted = new HashSet<>();
            return fix -> {
                List<Alert> alerts = new ArrayList<>();
                for (PlannedStop stop : stops) {
                    if (!alerted.contains(stop.getStopId()) && distanceM(fix, stop) <= radiusM) {
                        alerted.add(stop.getStopId());
                        alerts.add(new Alert(stop.getStopId(), fix.deviceTime(), fix.deviceTime()));
                    }
                }
                return alerts;
            };
        });
    }

    /**
     * The usual refinement: once per stop, when fixes have stayed inside the radius for {@code dwell} by device
     * time. A fix outside starts the wait again.
     */
    static Named geofenceWithTimer(double radiusM, Duration dwell) {
        return new Named("Geofence, %.0f m, inside for %d s".formatted(radiusM, dwell.toSeconds()), plan -> {
            List<PlannedStop> stops = plan.getStops();
            Map<String, Instant> insideSince = new HashMap<>();
            Set<String> alerted = new HashSet<>();
            return fix -> {
                List<Alert> alerts = new ArrayList<>();
                for (PlannedStop stop : stops) {
                    String stopId = stop.getStopId();
                    if (distanceM(fix, stop) > radiusM) {
                        insideSince.remove(stopId);
                        continue;
                    }
                    Instant since = insideSince.computeIfAbsent(stopId, id -> fix.deviceTime());
                    if (!alerted.contains(stopId) && !fix.deviceTime().isBefore(since.plus(dwell))) {
                        alerted.add(stopId);
                        alerts.add(new Alert(stopId, fix.deviceTime(), since));
                    }
                }
                return alerts;
            };
        });
    }

    /** The state machine in tracking-streams, exactly as it runs there. */
    static Named dwellRules(String name, ArrivalTracker.Settings settings) {
        ArrivalTracker tracker = new ArrivalTracker(settings);
        return new Named(name, plan -> new Detector() {
            private RouteArrivals state;

            @Override
            public List<Alert> accept(Fix fix) {
                ArrivalTracker.Result result = tracker.accept(state, fix, plan);
                state = result.state();
                List<Alert> alerts = new ArrayList<>();
                for (StopEvent event : result.events()) {
                    if (event.getState() == StopState.AT_STOP) {
                        alerts.add(new Alert(event.getStopId(), event.getConfirmedTime(), event.getEventTime()));
                    }
                }
                return alerts;
            }
        });
    }

    private static double distanceM(Fix fix, PlannedStop stop) {
        double lat = stop.getLocation().getLat();
        double lon = stop.getLocation().getLon();
        double x = Math.toRadians(lon - fix.lon()) * Math.cos(Math.toRadians((fix.lat() + lat) / 2));
        double y = Math.toRadians(lat - fix.lat());
        return Math.sqrt(x * x + y * y) * 6_371_008.8;
    }
}
