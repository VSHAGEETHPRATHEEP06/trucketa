package io.github.vshageethpratheep06.trucketa.simulator.domain;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * One trip, as planned and as driven. The platform is only told the plan; the legs are the ground truth.
 *
 * @param depot        where the trip starts and ends
 * @param plannedStops stop geocodes in planned order: what the route plan says
 * @param plannedDwell how long the planner expects each stop to take
 * @param legs         what the truck really drives, in order: to where it parks at each stop, in the order the
 *                     driver visits them, then back to the depot
 */
public record SimulatedRoute(GeoPoint depot, List<GeoPoint> plannedStops, Duration plannedDwell, List<Leg> legs) {

    /** A wait on the road, {@code atM} metres along a leg: a red light. */
    public record Hold(double atM, Duration duration) {
    }

    /**
     * A straight drive from {@code from} to {@code to} with its red lights in order, ending at the stop with plan
     * index {@code stop} for {@code dwell}, or back at the depot ({@code stop} = -1).
     */
    public record Leg(GeoPoint from, GeoPoint to, List<Hold> holds, int stop, Duration dwell) {

        public Leg {
            holds = List.copyOf(holds);
        }

        public double lengthM() {
            return from.distanceTo(to);
        }
    }

    public SimulatedRoute {
        if (plannedStops.isEmpty()) {
            throw new IllegalArgumentException("A route needs at least one stop");
        }
        plannedStops = List.copyOf(plannedStops);
        legs = List.copyOf(legs);
    }

    /** Straight from stop to stop in planned order, parking on the geocodes, with no traffic. */
    public static SimulatedRoute direct(GeoPoint depot, List<GeoPoint> stops, Duration dwell) {
        List<Leg> legs = new ArrayList<>();
        GeoPoint from = depot;
        for (int i = 0; i < stops.size(); i++) {
            legs.add(new Leg(from, stops.get(i), List.of(), i, dwell));
            from = stops.get(i);
        }
        legs.add(new Leg(from, depot, List.of(), -1, Duration.ZERO));
        return new SimulatedRoute(depot, stops, dwell, legs);
    }

    /** Plan indexes of the stops, in the order the driver really visits them. */
    public List<Integer> visitOrder() {
        return legs.stream().filter(leg -> leg.stop() >= 0).map(Leg::stop).toList();
    }
}
