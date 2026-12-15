package io.github.vshageethpratheep06.trucketa.tracking.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimes;

/**
 * Turns the latest position of a route into progress along its planned path and ETAs for every stop: a naive ETA,
 * and a history ETA once a travel-time model has been published.
 *
 * <p><b>Matching.</b> Each fix is matched to the path only within a window ahead of the previous match, so a fix
 * near a crossing leg cannot jump the truck forward or back. Within the window, where the path passes the same place
 * twice (driving back the way it came from a stop), the fix goes to the stretch reached first, of the points within
 * {@value #MATCH_TOLERANCE_M} m of the nearest. Progress never decreases: GPS noise along the road does not move the
 * truck backwards.
 *
 * <p><b>Stops out of order.</b> A driver who goes to a later stop first leaves the planned path, and the window does
 * not reach the truck again. So when a fix is off route for the second time in a row and within
 * {@value #REJOIN_AT_STOP_M} m of a stop further on, progress carries on from that stop (ADR 0016). The stops skipped
 * count as passed, although their deliveries are still to come: progress follows the path, and arrival detection
 * reports each delivery when it happens. Only a stop will do, not any point of the path: a truck off its path
 * crosses later legs of it all the time.
 *
 * <p><b>Naive ETA</b> ({@value #MODEL}): remaining distance divided by a smoothed speed of progress, plus the
 * planned dwell at every stop still to visit before the target. It is the baseline that the calibrated model
 * must beat, so it is kept deliberately simple.
 *
 * <p><b>History ETA</b> ({@value HistoryEta#MODEL}), once a travel-time model has been published: see
 * {@link HistoryEta}. A truck within {@value #PARKED_ZONE_M} m of the last stop it reached is taken to be parked
 * there until its dwell is over, counted from when it reached the stop. For its pace factor, each interval between
 * two positions that the truck spent driving is added up, with the time the history expected for it. Not driving: either fix within 60 m of the depot or of a
 * stop, where the truck may be parked (either, so that one fix thrown away by GPS error while it is parked does not
 * count the rest of its stop as driving); off route; after the route is completed; or across a silence of more than
 * 60 s, in which it may have stopped anywhere.
 *
 * <p><b>Delivery window</b>, once the model carries a calibration ({@link EtaWindows}, ADR 0017): around each history
 * ETA, by how far ahead it puts the stop. It never starts before the position's device time.
 */
public final class ProgressTracker {

    public static final String MODEL = "naive-v1";

    /** A fix within this distance of a stop's point on the path counts as having reached it. */
    static final double STOP_REACHED_M = 40;
    /** Farther than this from the path, the truck is off route and progress is held. */
    static final double OFF_ROUTE_M = 150;
    /**
     * Off route for the second fix in a row and this close to a stop further on, the truck is at that stop: the
     * driver has changed the order of the stops.
     */
    static final double REJOIN_AT_STOP_M = 50;
    /** Of the points of the path this close to as near as the nearest, a fix is matched to the earliest. */
    static final double MATCH_TOLERANCE_M = 25;
    /** How far behind the previous match a new match may land (absorbs noise along the road). */
    static final double BACKTRACK_M = 50;
    /** Smallest look-ahead window, and the speed bound used to widen it after a gap. */
    static final double MIN_LOOKAHEAD_M = 300;
    static final double MAX_SPEED_MPS = 35;
    /** Weight of each new speed sample in the moving average. */
    static final double SPEED_ALPHA = 0.2;
    /** Below this speed of progress the truck counts as stopped, and the sample is ignored. */
    static final double MOVING_MPS = 1.0;
    /** Within this of the depot or of a stop, time is not counted as driving: the truck may be parked there. */
    static final double PARKED_ZONE_M = 60;
    /** Nor is a silence longer than this. */
    static final double MAX_DRIVING_GAP_S = 60;

    private ProgressTracker() {
    }

    /**
     * @param previous the route's last progress, or {@code null} before its first fix
     * @return the new progress, or {@code null} if this position is not newer than the previous one
     */
    public static RouteProgress update(RouteProgress previous, RoutePosition position, RoutePlan plan) {
        return update(previous, position, RouteGeometry.of(plan), null);
    }

    /**
     * @param previous the route's last progress, or {@code null} before its first fix
     * @param geometry the path of the route's current plan
     * @param times    segment travel times, or {@code null} while none have been published: then there are no
     *                 history ETAs
     * @return the new progress, or {@code null} if this position is not newer than the previous one
     */
    public static RouteProgress update(RouteProgress previous, RoutePosition position, RouteGeometry geometry,
                                       TravelTimes times) {
        RoutePlan plan = geometry.plan();
        if (previous != null && previous.getPlanVersion() != plan.getVersion()) {
            previous = null; // the plan changed: start again from the new plan
        }
        if (previous != null && !position.getDeviceTime().isAfter(previous.getDeviceTime())) {
            return null;
        }

        double along;
        double offRouteM;
        double speed = plan.getPlannedSpeedMps();
        double driven = 0;
        double expected = 0;
        if (previous == null) {
            RouteGeometry.Match match = geometry.matchFirst(position.getLat(), position.getLon(), MATCH_TOLERANCE_M);
            along = match.distanceAlongM();
            offRouteM = match.offRouteM();
        } else {
            double seconds = Duration.between(previous.getDeviceTime(), position.getDeviceTime()).toMillis() / 1000.0;
            double prevAlong = previous.getDistanceAlongM();
            double lookahead = Math.max(MIN_LOOKAHEAD_M, MAX_SPEED_MPS * seconds);
            RouteGeometry.Match match = geometry.match(position.getLat(), position.getLon(),
                    prevAlong - BACKTRACK_M, prevAlong + lookahead, MATCH_TOLERANCE_M);
            if (match.offRouteM() > OFF_ROUTE_M && previous.getOffRoute()) {
                RouteGeometry.Match laterStop = geometry.stopWithin(position.getLat(), position.getLon(),
                        prevAlong + STOP_REACHED_M, REJOIN_AT_STOP_M);
                if (laterStop != null) {
                    match = laterStop;
                }
            }
            offRouteM = match.offRouteM();
            along = offRouteM > OFF_ROUTE_M ? prevAlong : Math.max(prevAlong, match.distanceAlongM());

            speed = previous.getSpeedEstimateMps();
            double sample = (along - prevAlong) / seconds;
            if (sample >= MOVING_MPS && sample <= MAX_SPEED_MPS) {
                speed = speed + SPEED_ALPHA * (sample - speed);
            }

            driven = previous.getDrivenSeconds();
            expected = previous.getExpectedDrivenSeconds();
            if (times != null && driving(previous, position, offRouteM, seconds, geometry)) {
                driven += seconds;
                expected += HistoryEta.seconds(geometry, prevAlong, along, previous.getDeviceTime(), times, 1);
            }
        }

        Instant now = position.getDeviceTime();
        boolean completed = along >= geometry.lengthM() - STOP_REACHED_M;
        RouteProgress progress = RouteProgress.newBuilder()
                .setRouteId(position.getRouteId())
                .setTruckId(position.getTruckId())
                .setPlanVersion(plan.getVersion())
                .setDeviceTime(position.getDeviceTime())
                .setLat(position.getLat())
                .setLon(position.getLon())
                .setDistanceAlongM(along)
                .setRouteLengthM(geometry.lengthM())
                .setOffRouteM(offRouteM)
                .setOffRoute(offRouteM > OFF_ROUTE_M)
                .setSpeedEstimateMps(speed)
                .setStatus(completed ? RouteStatus.COMPLETED : RouteStatus.IN_PROGRESS)
                .setStops(stopEtas(geometry, along, speed, now, reachedTimes(previous, geometry, along, now)))
                .setEtaModel(MODEL)
                .setDrivenSeconds(driven)
                .setExpectedDrivenSeconds(expected)
                .setTravelTimesVersion(times == null ? null : times.version())
                .setReceivedTime(position.getReceivedTime())
                .build();
        if (times != null) {
            List<Instant> historyEtas = HistoryEta.etas(geometry, along, now, restOfDwell(geometry, progress, times),
                    times, HistoryEta.paceFactor(driven, expected, HistoryEta.PRIOR_SECONDS));
            EtaWindows windows = times.windows();
            for (int i = 0; i < historyEtas.size(); i++) {
                StopProgress stop = progress.getStops().get(i);
                Instant eta = historyEtas.get(i);
                stop.setHistoryEta(eta);
                if (eta != null && windows != null) {
                    EtaWindows.Window window = windows.around(eta, now);
                    stop.setWindowStart(window.start());
                    stop.setWindowEnd(window.end());
                }
            }
        }
        return progress;
    }

    /** Whether the truck spent the time since the previous position driving the path. */
    private static boolean driving(RouteProgress previous, RoutePosition position, double offRouteM, double seconds,
                                   RouteGeometry route) {
        return previous.getStatus() == RouteStatus.IN_PROGRESS && !previous.getOffRoute() && offRouteM <= OFF_ROUTE_M
                && seconds <= MAX_DRIVING_GAP_S
                && !route.nearStopOrDepot(previous.getLat(), previous.getLon(), PARKED_ZONE_M)
                && !route.nearStopOrDepot(position.getLat(), position.getLon(), PARKED_ZONE_M);
    }

    private static boolean passed(RouteGeometry geometry, int stop, double along) {
        return geometry.stopDistanceM(stop) - along <= STOP_REACHED_M;
    }

    /**
     * When each stop was reached: kept from the previous progress, or now for a stop reached by this fix. Null for
     * a stop not reached yet, or reached before the first progress of this plan, when nobody knows when.
     */
    private static List<Instant> reachedTimes(RouteProgress previous, RouteGeometry geometry, double along,
                                              Instant now) {
        List<Instant> reached = new ArrayList<>(geometry.stops().size());
        for (int i = 0; i < geometry.stops().size(); i++) {
            StopProgress before = previous == null ? null : previous.getStops().get(i);
            Instant at = null;
            if (passed(geometry, i, along) && before != null) {
                at = before.getPassed() ? before.getReachedAt() : now;
            }
            reached.add(at);
        }
        return reached;
    }

    /**
     * Seconds the truck is still expected to stay at the last stop it reached, if it is parked there: that stop's
     * expected dwell ({@link HistoryEta#dwellSeconds}) from when it got there, as far as it is not over. 0 if the
     * truck is more than {@value #PARKED_ZONE_M} m from that stop, or nobody knows when it got there.
     */
    public static double restOfDwell(RouteGeometry geometry, RouteProgress progress, TravelTimes times) {
        List<StopProgress> stops = progress.getStops();
        int last = -1;
        for (int i = 0; i < stops.size() && stops.get(i).getPassed(); i++) {
            last = i;
        }
        if (last < 0 || stops.get(last).getReachedAt() == null
                || geometry.distanceToStopM(last, progress.getLat(), progress.getLon()) > PARKED_ZONE_M) {
            return 0;
        }
        double since = Duration.between(stops.get(last).getReachedAt(), progress.getDeviceTime()).toMillis() / 1000.0;
        return Math.max(0, HistoryEta.dwellSeconds(geometry.stops().get(last), times) - since);
    }

    private static List<StopProgress> stopEtas(RouteGeometry geometry, double along, double speed, Instant now,
                                               List<Instant> reached) {
        List<StopProgress> result = new ArrayList<>(geometry.stops().size());
        double dwellBefore = 0;
        for (int i = 0; i < geometry.stops().size(); i++) {
            PlannedStop stop = geometry.stops().get(i);
            double remaining = Math.max(0, geometry.stopDistanceM(i) - along);
            boolean passed = passed(geometry, i, along);
            Instant eta = null;
            if (!passed) {
                double seconds = remaining / speed + dwellBefore;
                eta = now.plusMillis(Math.round(seconds * 1000));
                dwellBefore += stop.getPlannedDwellSeconds();
            }
            result.add(StopProgress.newBuilder()
                    .setStopId(stop.getStopId())
                    .setSequence(stop.getSequence())
                    .setPassed(passed)
                    .setDistanceRemainingM(remaining)
                    .setEta(eta)
                    .setReachedAt(reached.get(i))
                    .build());
        }
        return result;
    }
}
