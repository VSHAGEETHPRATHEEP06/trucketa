package io.github.vshageethpratheep06.trucketa.simulator.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Where a truck really is. It drives the legs of its {@link SimulatedRoute} at its own speed, slowed by any
 * {@link Traffic}, waits at the red lights on them, waits at each stop for that stop's dwell, and finishes back at
 * the depot. Its {@link #visits()} are the ground truth that arrival detection and ETAs are scored against.
 *
 * <p>Straight legs are a placeholder; road geometry from OpenStreetMap would replace them.
 */
public final class SimulatedTruck {

    /**
     * Where the truck is at {@code time}. {@code atStop} is the plan index of the stop it is parked at, or -1
     * while it drives, waits at a red light, or has finished.
     */
    public record State(Instant time, GeoPoint position, double speedMps, double headingDeg, int atStop) {
    }

    /** A real delivery: the truck was parked at the stop with this plan index from arrival to departure. */
    public record Visit(int stop, Instant arrivedAt, Instant departedAt) {
    }

    private final String routeId;
    private final String truckId;
    private final SimulatedRoute route;
    private final double speedMps;
    private final Traffic traffic;
    private final List<Visit> visits = new ArrayList<>();

    private int leg;
    private double along;
    private int nextHold;
    private GeoPoint position;
    private double heading;
    private Instant waitingUntil;
    private Instant dwellingUntil;
    private Instant arrivedAt;
    private boolean finished;

    public SimulatedTruck(String routeId, String truckId, SimulatedRoute route, double speedMps) {
        this(routeId, truckId, route, speedMps, Traffic.none());
    }

    /** @param speedMps the truck's own speed, on an empty road */
    public SimulatedTruck(String routeId, String truckId, SimulatedRoute route, double speedMps, Traffic traffic) {
        this.routeId = routeId;
        this.truckId = truckId;
        this.route = route;
        this.speedMps = speedMps;
        this.traffic = traffic;
        this.position = route.depot();
    }

    /** Moves the truck on by {@code elapsed} and returns where it is at {@code now}. */
    public State advance(Instant now, Duration elapsed) {
        if (finished) {
            return stopped(now, -1);
        }
        SimulatedRoute.Leg current = route.legs().get(leg);
        if (waitingUntil != null) {
            if (now.isBefore(waitingUntil)) {
                return stopped(now, -1);
            }
            waitingUntil = null;
            nextHold++;
        }
        if (dwellingUntil != null) {
            if (now.isBefore(dwellingUntil)) {
                return stopped(now, current.stop());
            }
            visits.add(new Visit(current.stop(), arrivedAt, now));
            dwellingUntil = null;
            leg++;
            along = 0;
            nextHold = 0;
            current = route.legs().get(leg);
        }

        heading = current.from().bearingTo(current.to());
        double speed = speedMps * traffic.speedFactor(position, now);
        double metres = speed * elapsed.toMillis() / 1000.0;
        double length = current.lengthM();
        double holdAt = nextHold < current.holds().size() ? current.holds().get(nextHold).atM() : Double.MAX_VALUE;
        if (along + metres >= Math.min(holdAt, length)) {
            if (holdAt < length) { // a red light
                along = holdAt;
                position = current.from().moveTowards(current.to(), along);
                waitingUntil = now.plus(current.holds().get(nextHold).duration());
                return stopped(now, -1);
            }
            along = length;
            position = current.to();
            if (current.stop() < 0) {
                finished = true; // back at the depot
                return stopped(now, -1);
            }
            arrivedAt = now;
            dwellingUntil = now.plus(current.dwell());
            return stopped(now, current.stop());
        }
        along += metres;
        position = current.from().moveTowards(current.to(), along);
        return new State(now, position, speed, heading, -1);
    }

    private State stopped(Instant now, int atStop) {
        return new State(now, position, 0, heading, atStop);
    }

    public boolean isFinished() {
        return finished;
    }

    /** Deliveries completed so far, in the order they happened. */
    public List<Visit> visits() {
        return List.copyOf(visits);
    }

    public SimulatedRoute route() {
        return route;
    }

    public String routeId() {
        return routeId;
    }

    public String truckId() {
        return truckId;
    }
}
