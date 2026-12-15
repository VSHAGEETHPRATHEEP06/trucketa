package io.github.vshageethpratheep06.trucketa.simulator.domain;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/**
 * Makes trips under the given {@link Conditions}: where the stops are, the order in which the driver really visits
 * them, where the truck parks, and where it waits at red lights.
 *
 * <p>The hazards that fool a naive geofence are made on purpose, at the rates the conditions give: a stop beside
 * the road to an earlier stop (the truck drives past the customer first), sometimes with a red light right beside
 * it, and a red light just before a stop.
 */
public final class RouteGenerator {

    private final Conditions conditions;
    private final Random random;

    public RouteGenerator(Conditions conditions, Random random) {
        this.conditions = conditions;
        this.random = random;
    }

    /**
     * @param stops   number of stops
     * @param radiusM stops lie between a fifth of this and this far from the depot, except those placed beside an
     *                earlier leg
     */
    public SimulatedRoute generate(GeoPoint depot, int stops, double radiusM, Duration plannedDwell) {
        if (stops < 1) {
            throw new IllegalArgumentException("A route needs at least one stop");
        }
        List<GeoPoint> planned = new ArrayList<>(stops);
        List<Integer> passedBy = new ArrayList<>();
        for (int s = 0; s < stops; s++) {
            if (s > 0 && chance(conditions.passByProbability())) {
                planned.add(beside(s > 1 ? planned.get(s - 2) : depot, planned.get(s - 1)));
                passedBy.add(s);
            } else {
                double distance = (0.2 + 0.8 * random.nextDouble()) * radiusM;
                double bearing = random.nextDouble() * 2 * Math.PI;
                planned.add(depot.offsetMetres(distance * Math.cos(bearing), distance * Math.sin(bearing)));
            }
        }

        List<Integer> order = new ArrayList<>(IntStream.range(0, stops).boxed().toList());
        if (stops > 1 && chance(conditions.swapProbability())) {
            int i = random.nextInt(stops - 1);
            Collections.swap(order, i, i + 1);
        }

        List<Draft> legs = new ArrayList<>();
        GeoPoint at = depot;
        for (int stop : order) {
            GeoPoint park = awayFrom(planned.get(stop), uniform(0, conditions.parkingOffsetMaxM()));
            Duration dwell = scale(plannedDwell, uniform(conditions.dwellMinFactor(), conditions.dwellMaxFactor()));
            Draft leg = new Draft(at, park, stop, dwell);
            addRedLights(leg);
            if (leg.length > 100 && chance(conditions.approachRedLightProbability())) {
                leg.holds.add(new SimulatedRoute.Hold(leg.length - uniform(20, 70),
                        wait(Duration.ofSeconds(5), conditions.redLightMax())));
            }
            legs.add(leg);
            at = park;
        }
        Draft home = new Draft(at, depot, -1, Duration.ZERO);
        addRedLights(home);
        legs.add(home);

        for (int stop : passedBy) {
            if (chance(conditions.passByRedLightProbability())) {
                addRedLightBeside(planned.get(stop), stop, legs);
            }
        }
        return new SimulatedRoute(depot, planned, plannedDwell, legs.stream().map(Draft::build).toList());
    }

    /** A point beside the middle part of the leg from {@code from} to {@code to}, on a random side. */
    private GeoPoint beside(GeoPoint from, GeoPoint to) {
        GeoPoint base = from.moveTowards(to, uniform(0.2, 0.8) * from.distanceTo(to));
        double side = Math.toRadians(from.bearingTo(to) + (random.nextBoolean() ? 90 : -90));
        double offset = uniform(conditions.passByMinM(), conditions.passByMaxM());
        return base.offsetMetres(offset * Math.cos(side), offset * Math.sin(side));
    }

    /** A red light at the point nearest the stop, on the leg the truck drives past it on before delivering there. */
    private void addRedLightBeside(GeoPoint stopPoint, int stop, List<Draft> legs) {
        Draft nearestLeg = null;
        double nearest = Double.MAX_VALUE;
        double nearestAt = 0;
        for (Draft leg : legs) {
            if (leg.stop == stop) {
                break; // only legs driven before the delivery
            }
            double along = alongM(leg.from, leg.to, stopPoint);
            double distance = leg.from.moveTowards(leg.to, along).distanceTo(stopPoint);
            if (distance < nearest && along > 10 && along < leg.length - 10) {
                nearest = distance;
                nearestLeg = leg;
                nearestAt = along;
            }
        }
        // A few metres of slack: the flat-earth geometry here is approximate.
        if (nearestLeg != null && nearest <= conditions.passByMaxM() + conditions.parkingOffsetMaxM() + 5) {
            nearestLeg.holds.add(new SimulatedRoute.Hold(nearestAt,
                    wait(Duration.ofSeconds(10), conditions.passByRedLightMax())));
        }
    }

    private void addRedLights(Draft leg) {
        if (leg.length < 100) {
            return;
        }
        int count = poisson(leg.length / 1000 * conditions.redLightsPerKm());
        for (int i = 0; i < count; i++) {
            leg.holds.add(new SimulatedRoute.Hold(uniform(30, leg.length - 30),
                    wait(Duration.ofSeconds(5), conditions.redLightMax())));
        }
    }

    /** Distance along the straight leg from {@code a} to {@code b} of the point nearest {@code p}. */
    static double alongM(GeoPoint a, GeoPoint b, GeoPoint p) {
        double cos = Math.cos(Math.toRadians(a.lat()));
        double bx = (b.lon() - a.lon()) * cos;
        double by = b.lat() - a.lat();
        double px = (p.lon() - a.lon()) * cos;
        double py = p.lat() - a.lat();
        double lengthSquared = bx * bx + by * by;
        if (lengthSquared == 0) {
            return 0;
        }
        double t = Math.clamp((px * bx + py * by) / lengthSquared, 0.0, 1.0);
        return t * a.distanceTo(b);
    }

    private GeoPoint awayFrom(GeoPoint point, double metres) {
        double bearing = random.nextDouble() * 2 * Math.PI;
        return point.offsetMetres(metres * Math.cos(bearing), metres * Math.sin(bearing));
    }

    private Duration wait(Duration shortest, Duration longest) {
        long extra = Math.max(0, longest.toMillis() - shortest.toMillis());
        return shortest.plusMillis(Math.round(random.nextDouble() * extra));
    }

    private static Duration scale(Duration duration, double factor) {
        return Duration.ofMillis(Math.round(duration.toMillis() * factor));
    }

    private int poisson(double mean) {
        double limit = Math.exp(-mean);
        double product = 1;
        int k = 0;
        do {
            k++;
            product *= random.nextDouble();
        } while (product > limit);
        return k - 1;
    }

    private double uniform(double from, double to) {
        return from + (to - from) * random.nextDouble();
    }

    private boolean chance(double probability) {
        return probability > 0 && random.nextDouble() < probability;
    }

    /** A leg being built: holds are added in any order and sorted at the end. */
    private static final class Draft {
        final GeoPoint from;
        final GeoPoint to;
        final int stop;
        final Duration dwell;
        final double length;
        final List<SimulatedRoute.Hold> holds = new ArrayList<>();

        Draft(GeoPoint from, GeoPoint to, int stop, Duration dwell) {
            this.from = from;
            this.to = to;
            this.stop = stop;
            this.dwell = dwell;
            this.length = from.distanceTo(to);
        }

        SimulatedRoute.Leg build() {
            holds.sort(Comparator.comparingDouble(SimulatedRoute.Hold::atM));
            return new SimulatedRoute.Leg(from, to, holds, stop, dwell);
        }
    }
}
