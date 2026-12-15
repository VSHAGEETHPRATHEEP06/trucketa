package io.github.vshageethpratheep06.trucketa.tracking.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.travel.Tile;

/**
 * The planned path of a route: depot, stops in sequence, and back to the depot, as straight legs.
 *
 * <p>Points are projected onto a local flat plane in metres around the depot. At city scale (tens of
 * kilometres) the error is well under a metre, far below GPS noise. Road geometry from OpenStreetMap would
 * replace the straight legs without changing this class's contract.
 *
 * <p>Built once per plan and reused: the tile stretches, which history ETAs walk, are worked out on first use.
 */
public final class RouteGeometry {

    /** A point on the path. */
    public record Match(double distanceAlongM, double offRouteM) {
    }

    public record Point(double lat, double lon) {
    }

    /** The stretch of the path from {@code fromM} to {@code toM} along it, which runs through one map tile. */
    public record TileStretch(Tile tile, double fromM, double toM) {
    }

    private static final double EARTH_RADIUS_M = 6_371_008.8;
    /** Tile stretches are found by sampling the path this often: their ends are right to within half of it. */
    static final double TILE_SAMPLE_M = 20;

    private final RoutePlan plan;
    private final double refLat;
    private final double refLon;
    private final double cosRef;
    private final double[] xs;
    private final double[] ys;
    private final double[] cumulative;
    private final List<PlannedStop> stops;
    private final double[] stopDistance;
    private List<TileStretch> tileStretches;

    private RouteGeometry(RoutePlan plan) {
        this.plan = plan;
        this.refLat = plan.getDepot().getLat();
        this.refLon = plan.getDepot().getLon();
        this.cosRef = Math.cos(Math.toRadians(refLat));
        this.stops = plan.getStops().stream().sorted(Comparator.comparingInt(PlannedStop::getSequence)).toList();

        List<LatLon> vertices = new ArrayList<>();
        vertices.add(plan.getDepot());
        stops.forEach(stop -> vertices.add(stop.getLocation()));
        if (plan.getReturnsToDepot()) {
            vertices.add(plan.getDepot());
        }
        int n = vertices.size();
        xs = new double[n];
        ys = new double[n];
        cumulative = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = x(vertices.get(i).getLon());
            ys[i] = y(vertices.get(i).getLat());
            if (i > 0) {
                cumulative[i] = cumulative[i - 1] + Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
            }
        }
        stopDistance = new double[stops.size()];
        for (int s = 0; s < stops.size(); s++) {
            stopDistance[s] = cumulative[s + 1];
        }
    }

    public static RouteGeometry of(RoutePlan plan) {
        return new RouteGeometry(plan);
    }

    /** The plan this path was built from. */
    public RoutePlan plan() {
        return plan;
    }

    public double lengthM() {
        return cumulative[cumulative.length - 1];
    }

    /** Stops in visiting order. */
    public List<PlannedStop> stops() {
        return stops;
    }

    /** Distance along the path at which the stop with this index (in visiting order) is reached. */
    public double stopDistanceM(int index) {
        return stopDistance[index];
    }

    /**
     * The point of the path nearest to (lat, lon), looking only between {@code fromM} and {@code toM} along the
     * path. The window is what stops a fix from snapping to another leg that happens to pass nearby.
     */
    public Match match(double lat, double lon, double fromM, double toM) {
        return match(lat, lon, fromM, toM, 0);
    }

    /**
     * Like {@link #match(double, double, double, double)}, but of the points within {@code toleranceM} of the
     * nearest, takes the earliest along the path. Where the path passes the same place twice, as it does when a
     * truck drives back the way it came from a stop, a fix belongs to the stretch the truck reaches first: GPS
     * error must not put it on the way back before it has got there.
     */
    public Match match(double lat, double lon, double fromM, double toM, double toleranceM) {
        double px = x(lon);
        double py = y(lat);
        List<Match> onLegs = new ArrayList<>(xs.length);
        double nearest = Double.MAX_VALUE;
        for (int i = 0; i + 1 < xs.length; i++) {
            double segStart = cumulative[i];
            double segLength = cumulative[i + 1] - segStart;
            double lo = Math.max(fromM, segStart);
            double hi = Math.min(toM, segStart + segLength);
            if (lo > hi) {
                continue;
            }
            double t = 0;
            if (segLength > 0) {
                double dx = xs[i + 1] - xs[i];
                double dy = ys[i + 1] - ys[i];
                t = ((px - xs[i]) * dx + (py - ys[i]) * dy) / (segLength * segLength);
                t = Math.clamp(t, (lo - segStart) / segLength, (hi - segStart) / segLength);
            }
            double mx = xs[i] + t * (xs[i + 1] - xs[i]);
            double my = ys[i] + t * (ys[i + 1] - ys[i]);
            Match onLeg = new Match(segStart + t * segLength, Math.hypot(px - mx, py - my));
            onLegs.add(onLeg);
            nearest = Math.min(nearest, onLeg.offRouteM());
        }
        Match earliest = null;
        for (Match onLeg : onLegs) { // in order along the path
            if (onLeg.offRouteM() <= nearest + toleranceM) {
                earliest = onLeg;
                break;
            }
        }
        return earliest;
    }

    /**
     * Match with no history, for a route's first fix: the whole path, with a tolerance. A truck at the depot is
     * starting the route, not finishing it.
     */
    public Match matchFirst(double lat, double lon, double toleranceM) {
        return match(lat, lon, 0, lengthM(), toleranceM);
    }

    /**
     * The first stop further along the path than {@code afterM} whose point is within {@code radiusM} of
     * (lat, lon) in a straight line, as a match at that stop; {@code null} if there is none.
     */
    public Match stopWithin(double lat, double lon, double afterM, double radiusM) {
        for (int s = 0; s < stops.size(); s++) {
            double distance = distanceToStopM(s, lat, lon);
            if (stopDistance[s] > afterM && distance <= radiusM) {
                return new Match(stopDistance[s], distance);
            }
        }
        return null;
    }

    /** Straight-line distance from (lat, lon) to the stop with this index (in visiting order). */
    public double distanceToStopM(int index, double lat, double lon) {
        return Math.hypot(x(lon) - xs[index + 1], y(lat) - ys[index + 1]);
    }

    /** Whether (lat, lon) is within {@code radiusM} of the depot or of a stop, in a straight line. */
    public boolean nearStopOrDepot(double lat, double lon, double radiusM) {
        double px = x(lon);
        double py = y(lat);
        for (int i = 0; i < xs.length; i++) {
            if (Math.hypot(px - xs[i], py - ys[i]) < radiusM) {
                return true;
            }
        }
        return false;
    }

    /** The point {@code alongM} metres along the path. */
    public Point pointAt(double alongM) {
        double target = Math.clamp(alongM, 0, lengthM());
        int i = 0;
        while (i + 2 < xs.length && cumulative[i + 1] < target) {
            i++;
        }
        double segLength = cumulative[i + 1] - cumulative[i];
        double t = segLength > 0 ? (target - cumulative[i]) / segLength : 0;
        double x = xs[i] + t * (xs[i + 1] - xs[i]);
        double y = ys[i] + t * (ys[i + 1] - ys[i]);
        return new Point(refLat + Math.toDegrees(y / EARTH_RADIUS_M),
                refLon + Math.toDegrees(x / (EARTH_RADIUS_M * cosRef)));
    }

    /** The tiles the path runs through, in order, each with the stretch of the path inside it. */
    public List<TileStretch> tileStretches() {
        if (tileStretches == null) {
            List<TileStretch> stretches = new ArrayList<>();
            Tile current = null;
            double from = 0;
            for (double at = 0; at < lengthM(); at += TILE_SAMPLE_M) {
                Point middle = pointAt(Math.min(at + TILE_SAMPLE_M / 2, lengthM()));
                Tile tile = Tile.of(middle.lat(), middle.lon());
                if (!tile.equals(current)) {
                    if (current != null) {
                        stretches.add(new TileStretch(current, from, at));
                    }
                    current = tile;
                    from = at;
                }
            }
            if (current != null) {
                stretches.add(new TileStretch(current, from, lengthM()));
            }
            tileStretches = List.copyOf(stretches);
        }
        return tileStretches;
    }

    private double x(double lon) {
        return Math.toRadians(lon - refLon) * EARTH_RADIUS_M * cosRef;
    }

    private double y(double lat) {
        return Math.toRadians(lat - refLat) * EARTH_RADIUS_M;
    }
}
