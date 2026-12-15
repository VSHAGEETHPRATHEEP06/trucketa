package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.UnaryOperator;

import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.GeoPoint;
import io.github.vshageethpratheep06.trucketa.simulator.domain.RouteGenerator;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Seeds;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedRoute;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedTruck;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Fix;

/**
 * One simulated trip: the plan the platform is given, the fixes in the order they reach it, and where the truck
 * really stopped. Used by the arrival and ETA evaluations, and by topology tests that need realistic data.
 */
public record SimulatedRun(RoutePlan plan, List<Upload> uploads, List<Visit> visits, SimulatedRoute route) {

    static final int STOPS = 6;
    static final double RADIUS_M = 3000;
    static final Duration PLANNED_DWELL = Duration.ofMinutes(2);
    static final double PLANNED_SPEED_MPS = 40 / 3.6;
    /** The device keeps reporting from the depot this long after the trip, as it would until switched off. */
    static final Duration TAIL = Duration.ofSeconds(60);
    private static final Instant START = Instant.parse("2026-12-11T08:00:00Z");
    static final GeoPoint DEPOT = new GeoPoint(6.9271, 79.8612);

    /** Fixes the device sent at {@code at}, in the order it sent them: a live fix, then any backlog. */
    public record Upload(Instant at, List<Fix> fixes) {
    }

    /** A real delivery: the truck was parked at the stop from {@code arrived} to {@code departed}. */
    public record Visit(String stopId, Instant arrived, Instant departed) {
    }

    /** A trip from 08:00 UTC on 2026-12-11, on empty roads. */
    public static SimulatedRun simulate(int number, Conditions conditions, long seed) {
        return simulate(number, conditions, seed, START, Traffic.none());
    }

    /** A trip that leaves the depot at {@code start}, in {@code traffic}. */
    public static SimulatedRun simulate(int number, Conditions conditions, long seed, Instant start,
                                        Traffic traffic) {
        return simulate(number, conditions, seed, start, traffic, UnaryOperator.identity());
    }

    /**
     * The same trip, with {@code change} made to the route the driver really drives once it has been generated. A
     * change that draws no random numbers from the trip's own generator leaves the rest of the trip as it was.
     */
    public static SimulatedRun simulate(int number, Conditions conditions, long seed, Instant start,
                                        Traffic traffic, UnaryOperator<SimulatedRoute> change) {
        Random random = new Random(Seeds.scramble(seed));
        SimulatedRoute route = change.apply(
                new RouteGenerator(conditions, random).generate(DEPOT, STOPS, RADIUS_M, PLANNED_DWELL));
        double speed = PLANNED_SPEED_MPS * (0.8 + 0.4 * random.nextDouble());
        String routeId = "R-EVAL-%04d".formatted(number);
        var truck = new SimulatedTruck(routeId, "T-EVAL", route, speed, traffic);
        var device = new SimulatedDevice(truck, conditions, random);

        List<Upload> uploads = new ArrayList<>();
        Instant now = start;
        Instant end = null;
        while (end == null || now.isBefore(end)) {
            now = now.plusSeconds(1);
            List<SimulatedDevice.Fix> sent = device.tick(now, Duration.ofSeconds(1));
            if (!sent.isEmpty()) {
                uploads.add(new Upload(now, sent.stream()
                        .map(f -> new Fix(f.pingId(), f.deviceTime(), f.lat(), f.lon(), f.speedMps()))
                        .toList()));
            }
            if (end == null && truck.isFinished() && !device.isOffline()) {
                end = now.plus(TAIL);
            }
            if (now.isAfter(start.plus(Duration.ofHours(8)))) {
                throw new IllegalStateException(routeId + " did not finish");
            }
        }
        List<Visit> visits = truck.visits().stream()
                .map(v -> new Visit(stopId(v.stop()), v.arrivedAt(), v.departedAt()))
                .toList();
        return new SimulatedRun(plan(routeId, route, LocalDate.ofInstant(start, ZoneOffset.UTC)), uploads, visits,
                route);
    }

    int fixCount() {
        return uploads.stream().mapToInt(upload -> upload.fixes().size()).sum();
    }

    /** Fixes that reached the platform after a newer one: backlogs. */
    int lateFixCount() {
        int late = 0;
        Instant newest = Instant.MIN;
        for (Upload upload : uploads) {
            for (Fix fix : upload.fixes()) {
                if (fix.deviceTime().isBefore(newest)) {
                    late++;
                } else {
                    newest = fix.deviceTime();
                }
            }
        }
        return late;
    }

    private static RoutePlan plan(String routeId, SimulatedRoute route, LocalDate serviceDate) {
        List<PlannedStop> stops = new ArrayList<>();
        for (int s = 0; s < route.plannedStops().size(); s++) {
            GeoPoint point = route.plannedStops().get(s);
            stops.add(new PlannedStop(stopId(s), s + 1, new LatLon(point.lat(), point.lon()),
                    (int) PLANNED_DWELL.toSeconds()));
        }
        return RoutePlan.newBuilder()
                .setRouteId(routeId)
                .setTruckId("T-EVAL")
                .setVersion(1)
                .setServiceDate(serviceDate)
                .setDepot(new LatLon(DEPOT.lat(), DEPOT.lon()))
                .setStops(stops)
                .setReturnsToDepot(true)
                .setPlannedSpeedMps(PLANNED_SPEED_MPS)
                .build();
    }

    private static String stopId(int index) {
        return "S%02d".formatted(index + 1);
    }
}
