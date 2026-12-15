package io.github.vshageethpratheep06.trucketa.simulator;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.GeoPoint;
import io.github.vshageethpratheep06.trucketa.simulator.domain.RouteGenerator;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice.Fix;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedRoute;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedTruck;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;

/**
 * Ticks every device once per ping interval and posts what they upload. Each truck's route plan is sent before
 * its first fix; when a truck is back at the depot it starts a new route with a new plan. Trucks meet the
 * hazards in {@link SimulatorProperties#conditions()}: red lights, customers they drive past, GPS jumps, and
 * signal loss. They drive slower near the depot, the city centre, and slower still in weekday rush hours
 * ({@link SimulatorProperties#cityTraffic()}).
 */
@Component
class FleetRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(FleetRunner.class);
    private static final int MAX_PENDING = 50_000;
    private static final DateTimeFormatter RUN = DateTimeFormatter.ofPattern("HHmmss").withZone(ZoneOffset.UTC);

    private final SimulatorProperties properties;
    private final Conditions conditions;
    private final Traffic traffic;
    private final IngestClient ingest;
    private final Clock clock;

    FleetRunner(SimulatorProperties properties, IngestClient ingest, Clock clock) {
        this.properties = properties;
        this.conditions = properties.conditions();
        this.traffic = properties.cityTraffic();
        this.ingest = ingest;
        this.clock = clock;
    }

    @Override
    public void run(String... args) throws InterruptedException {
        Random random = properties.seed() == 0 ? new Random() : new Random(properties.seed());
        RouteGenerator routes = new RouteGenerator(conditions, random);
        Deque<IngestClient.Plan> plansToSend = new ArrayDeque<>();
        List<SimulatedDevice> devices = new ArrayList<>();
        int[] trips = new int[properties.trucks() + 1];
        Instant runStart = clock.instant();
        for (int truck = 1; truck <= properties.trucks(); truck++) {
            devices.add(newTrip(runStart, truck, ++trips[truck], random, routes, plansToSend));
        }
        log.info("Simulating {} trucks, posting to {}", devices.size(), properties.ingestUrl());

        Instant start = clock.instant();
        Instant last = start;
        Instant nextTick = start;
        Instant nextReport = start.plusSeconds(10);
        List<Fix> pending = new ArrayList<>();
        long sent = 0;
        int routesDone = 0;

        while (properties.duration().isZero() || clock.instant().isBefore(start.plus(properties.duration()))) {
            // Fixed rate: the time spent posting counts towards the interval, so a slow ingest does not
            // quietly lower the ping rate.
            nextTick = nextTick.plus(properties.pingInterval());
            Duration wait = Duration.between(clock.instant(), nextTick);
            if (wait.isPositive()) {
                Thread.sleep(wait);
            }
            Instant now = clock.instant();
            Duration elapsed = Duration.between(last, now);
            last = now;

            for (int i = 0; i < devices.size(); i++) {
                SimulatedDevice device = devices.get(i);
                pending.addAll(device.tick(now, elapsed));
                if (device.truck().isFinished() && !device.isOffline()) {
                    routesDone++;
                    int truck = i + 1;
                    devices.set(i, newTrip(runStart, truck, ++trips[truck], random, routes, plansToSend));
                }
            }
            try {
                while (!plansToSend.isEmpty()) {
                    ingest.submit(plansToSend.peek());
                    plansToSend.pop();
                }
                ingest.send(pending);
                sent += pending.size();
                pending.clear();
            } catch (RestClientException e) {
                log.warn("Ingest unavailable, keeping {} fixes for the next tick: {}", pending.size(), e.getMessage());
                if (pending.size() > MAX_PENDING) {
                    pending.subList(0, pending.size() - MAX_PENDING).clear();
                }
            }
            if (now.isAfter(nextReport)) {
                long offline = devices.stream().filter(SimulatedDevice::isOffline).count();
                log.info("Sent {} fixes so far; {} routes completed; {} of {} devices offline",
                        sent, routesDone, offline, devices.size());
                nextReport = now.plusSeconds(10);
            }
        }
        log.info("Done: sent {} fixes, {} routes completed", sent, routesDone);
    }

    /**
     * {@code R-<day>-<run>-<truck>-<trip>}, where the run is the UTC time at which the simulator started. A route id
     * must name one route: the travel-time job joins ETAs to arrivals by it (ADR 0017), and the notifier remembers
     * by it what it has told (ADR 0018). Without the run, a second run on the same day would reuse the first run's
     * ids.
     */
    static String routeId(LocalDate day, Instant runStart, int truckNo, int trip) {
        return "R-%s-%s-%03d-%d".formatted(day.format(DateTimeFormatter.BASIC_ISO_DATE), RUN.format(runStart),
                truckNo, trip);
    }

    private SimulatedDevice newTrip(Instant runStart, int truckNo, int trip, Random random, RouteGenerator routes,
                                    Deque<IngestClient.Plan> plansToSend) {
        GeoPoint depot = new GeoPoint(properties.depotLat(), properties.depotLon());
        LocalDate day = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        String routeId = routeId(day, runStart, truckNo, trip);
        String truckId = "T-%03d".formatted(truckNo);
        double plannedSpeed = properties.speedKmh() / 3.6;

        SimulatedRoute route = routes.generate(depot, properties.stopsPerRoute(), properties.stopRadiusKm() * 1000,
                properties.dwell());
        // Real trucks are faster or slower than the planner assumed.
        double actualSpeed = plannedSpeed * (0.8 + 0.4 * random.nextDouble());
        var truck = new SimulatedTruck(routeId, truckId, route, actualSpeed, traffic);

        // The plan has the geocodes in planned order; the truck parks near them, in the order its driver chooses.
        List<IngestClient.Stop> plannedStops = new ArrayList<>();
        for (int s = 0; s < route.plannedStops().size(); s++) {
            GeoPoint stop = route.plannedStops().get(s);
            plannedStops.add(new IngestClient.Stop("%s-S%02d".formatted(routeId, s + 1), s + 1,
                    stop.lat(), stop.lon(), (int) properties.dwell().toSeconds()));
        }
        plansToSend.add(new IngestClient.Plan(routeId, truckId, 1, day,
                new IngestClient.Point(depot.lat(), depot.lon()), plannedStops, true, plannedSpeed));

        return new SimulatedDevice(truck, conditions, random);
    }
}
