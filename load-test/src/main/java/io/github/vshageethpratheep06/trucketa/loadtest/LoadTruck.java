package io.github.vshageethpratheep06.trucketa.loadtest;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import io.github.vshageethpratheep06.trucketa.simulator.domain.RouteGenerator;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Seeds;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedRoute;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedTruck;

/**
 * One truck of a load test, as its device behaves: it records a fix every second and uploads what it has recorded
 * every {@link Fleet#uploadEvery()}, the way telematics devices batch their uploads. Back at the depot, it starts a
 * new route, whose plan must reach the platform before the route's first fix. A device that misses an
 * acknowledgement sends the same fixes again with its next upload; tracking-streams drops the copies (ADR 0013).
 *
 * <p>Routes, plans and ids are made as the fleet simulator makes them. Not thread-safe: one load-test user drives
 * one truck.
 */
public final class LoadTruck {

    /**
     * What the device sends at one upload: the plan of a route it has just started, if any, which goes first, then
     * its fixes. Either may be missing.
     */
    public record Upload(String planJson, List<SimulatedDevice.Fix> fixes) {

        /** The fixes as the ingest API takes them, or null if there are none. */
        public String pingsJson() {
            return fixes.isEmpty() ? null : Json.pings(fixes);
        }
    }

    static final Duration SAMPLE_EVERY = Duration.ofSeconds(1);
    private static final DateTimeFormatter RUN = DateTimeFormatter.ofPattern("HHmmss").withZone(ZoneOffset.UTC);

    private final Fleet fleet;
    private final int number;
    private final String truckId;
    private final Random random;
    private final RouteGenerator routes;
    private SimulatedDevice device;
    private String routeId;
    private int trip;
    private Instant lastSample;
    private String planToSend;
    private List<SimulatedDevice.Fix> unacknowledged = List.of();

    LoadTruck(Fleet fleet, int number, Instant start) {
        this.fleet = fleet;
        this.number = number;
        this.truckId = "L-%05d".formatted(number);
        this.random = new Random(Seeds.scramble(fleet.seed() ^ Seeds.scramble(number)));
        this.routes = new RouteGenerator(fleet.conditions(), random);
        this.lastSample = start;
        startRoute(start);
    }

    /**
     * The device's upload at {@code now}: a fix for each second since the last upload, or while it was offline
     * none, and then the backlog; and, if the previous upload was not acknowledged, that upload again.
     */
    public Upload upload(Instant now) {
        List<SimulatedDevice.Fix> recorded = new ArrayList<>();
        while (!lastSample.plus(SAMPLE_EVERY).isAfter(now)) {
            lastSample = lastSample.plus(SAMPLE_EVERY);
            recorded.addAll(device.tick(lastSample, SAMPLE_EVERY));
            if (device.truck().isFinished() && !device.isOffline()) {
                startRoute(lastSample);
            }
        }
        String plan = planToSend;
        planToSend = null;
        if (recorded.isEmpty()) {
            return new Upload(plan, List.of()); // offline: an unacknowledged upload waits for the next one
        }
        List<SimulatedDevice.Fix> fixes = recorded;
        if (!unacknowledged.isEmpty()) {
            fixes.addAll(unacknowledged);
        }
        unacknowledged = random.nextDouble() < fleet.resendProbability() ? List.copyOf(fixes) : List.of();
        return new Upload(plan, List.copyOf(fixes));
    }

    /**
     * {@code upload} did not get through. The device sends it again with its next upload, as when an
     * acknowledgement is lost, and a plan that did not get through goes again first.
     */
    public void notSent(Upload upload) {
        if (upload.planJson() != null) {
            if (planToSend != null) {
                throw new IllegalStateException(truckId + " finished a route before its plan was sent");
            }
            planToSend = upload.planJson();
        }
        if (!upload.fixes().isEmpty()) {
            unacknowledged = upload.fixes();
        }
    }

    public String truckId() {
        return truckId;
    }

    /** The route the truck is driving now. */
    public String routeId() {
        return routeId;
    }

    private void startRoute(Instant at) {
        if (planToSend != null) {
            // A route takes far longer than the longest gap between uploads (Fleet.MAX_UPLOAD_EVERY).
            throw new IllegalStateException(truckId + " finished a route before its plan was sent");
        }
        trip++;
        LocalDate day = LocalDate.ofInstant(at, ZoneOffset.UTC);
        routeId = "R-%s-%s-L%05d-%d".formatted(day.format(DateTimeFormatter.BASIC_ISO_DATE),
                RUN.format(fleet.runStart()), number, trip);
        SimulatedRoute route = routes.generate(fleet.depot(), fleet.stopsPerRoute(), fleet.stopRadiusM(),
                fleet.plannedDwell());
        // Real trucks are faster or slower than the planner assumed.
        double speed = fleet.plannedSpeedMps() * (0.8 + 0.4 * random.nextDouble());
        device = new SimulatedDevice(new SimulatedTruck(routeId, truckId, route, speed, fleet.traffic()),
                fleet.conditions(), random);
        planToSend = Json.plan(routeId, truckId, day, fleet.depot(), route.plannedStops(), fleet.plannedDwell(),
                fleet.plannedSpeedMps());
    }
}
