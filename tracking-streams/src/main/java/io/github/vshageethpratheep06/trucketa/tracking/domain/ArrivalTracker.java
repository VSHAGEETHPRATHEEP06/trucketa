package io.github.vshageethpratheep06.trucketa.tracking.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.vshageethpratheep06.trucketa.contracts.Dwell;
import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.HeldFix;
import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RouteArrivals;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.contracts.StopTracking;

/**
 * Confirms that a truck is at a stop from evidence, not from one fix inside a geofence (ADR 0009). GPS jumps,
 * trucks drive past customers, and they wait at red lights beside them.
 *
 * <p><b>Per stop:</b> {@code EN_ROUTE → APPROACHING → AT_STOP → DEPARTED}.
 * <ul>
 *   <li>APPROACHING within {@code approachM} of the stop; back to EN_ROUTE beyond {@code passedByM} if the truck
 *       drove past.</li>
 *   <li>AT_STOP once the truck has been stopped (device speed at most {@code stoppedMps}) for {@code dwell}, at an
 *       average position within {@code geofenceM} of the stop. For a stop that is not next in the plan the dwell
 *       must last {@code outOfSequenceDwell}: drivers do change the order, but a red light beside a later customer
 *       is more common. Next in the plan is the first stop not yet arrived at, or the first after the furthest one
 *       arrived at.</li>
 *   <li>DEPARTED after {@code departFixes} moving fixes in a row beyond {@code departM}, at the last stopped fix of
 *       the dwell that confirmed the arrival. Once the truck has moved off, stopping again inside {@code departM}
 *       (a red light just down the road) is not more time at the stop (ADR 0016).</li>
 * </ul>
 * The dwell belongs to the truck, not to a stop: one dwell can confirm two stops at the same address.
 *
 * <p><b>Event time.</b> Fixes are applied in device-time order. A silence longer than {@code gap} usually means
 * the device lost signal and will upload its backlog right after its next live fix, so from then on fixes are held
 * until the backlog has filled the silence and a newer live fix has arrived, or until {@code holdFor} of newer
 * fixes has arrived without it. If the signal is lost again before then, the wait starts over from the live fix that
 * ends the new silence. A fix older than one already applied arrives too late and is only counted.
 *
 * <p>Plain Java on the generated Avro classes, like the other trackers here: no Kafka, no Spring. The state is
 * updated in place.
 */
public final class ArrivalTracker {

    public static final String DETECTOR = "dwell-v1";
    private static final double EARTH_RADIUS_M = 6_371_008.8;

    /**
     * @param geofenceM          a dwell whose average position is this close to a stop can be an arrival there
     * @param approachM          APPROACHING within this distance of the stop
     * @param passedByM          back to EN_ROUTE beyond this distance, if the truck never stopped
     * @param stoppedMps         a device speed at or below this is stopped
     * @param movingMps          a device speed above this is moving, which ends a dwell; in between changes nothing
     * @param dwell              stopped this long confirms an arrival at the next stop in the plan
     * @param outOfSequenceDwell stopped this long confirms an arrival at any other stop
     * @param minFixes           fewest fixes in a dwell, so two fixes either side of a silence prove nothing
     * @param jumpM              a fix farther than this from the dwell's average position is a GPS jump: it is left
     *                           out of the average, and while the device reports no movement the dwell goes on
     * @param departM            departure needs fixes beyond this distance from the stop
     * @param departFixes        ... this many moving fixes in a row
     * @param gap                a silence longer than this is a signal loss: hold the next fixes for the backlog
     * @param holdFor            hold until this much newer data (by device time) has arrived at most; zero applies
     *                           every fix at once, so a backlog arrives too late to use
     * @param maxHeld            hold at most this many fixes
     */
    public record Settings(double geofenceM, double approachM, double passedByM, double stoppedMps, double movingMps,
                           Duration dwell, Duration outOfSequenceDwell, int minFixes, double jumpM, double departM,
                           int departFixes, Duration gap, Duration holdFor, int maxHeld) {

        public static Settings defaults() {
            return new Settings(75, 500, 750, 1.0, 3.0, Duration.ofSeconds(60), Duration.ofSeconds(120), 5, 50, 100, 2,
                    Duration.ofSeconds(10), Duration.ofSeconds(30), 900);
        }
    }

    /** A fix as arrival detection needs it. {@code speedMps} is null when the device reported none. */
    public record Fix(String pingId, Instant deviceTime, double lat, double lon, Double speedMps) {

        public static Fix of(GpsPing ping) {
            return new Fix(ping.getPingId(), ping.getDeviceTime(), ping.getLat(), ping.getLon(), ping.getSpeedMps());
        }
    }

    /** The route's state after a fix, and the stop events the fix confirmed, oldest first. */
    public record Result(RouteArrivals state, List<StopEvent> events) {
    }

    private final Settings settings;

    public ArrivalTracker(Settings settings) {
        this.settings = settings;
    }

    /**
     * Applies one fix, in the order fixes arrive.
     *
     * @param state the route's state, or {@code null} before its first fix
     */
    public Result accept(RouteArrivals state, Fix fix, RoutePlan plan) {
        RouteArrivals route = forPlan(state, plan);
        List<StopEvent> events = new ArrayList<>();
        Instant last = route.getLastFixTime();
        if (last != null && !fix.deviceTime().isAfter(last)) {
            route.setLateFixes(route.getLateFixes() + 1);
            return new Result(route, events);
        }
        List<HeldFix> held = withFix(route.getHeld(), fix);
        if (!canApply(last, held)) {
            route.setHeld(held);
            return new Result(route, events);
        }
        route.setHeld(new ArrayList<>());
        for (HeldFix next : held) {
            apply(route, next, events);
        }
        return new Result(route, events);
    }

    // ---- Event time: hold fixes after a silence until the backlog is in ----

    /** The held fixes plus this one, sorted by device time. A resend of a held fix changes nothing. */
    private static List<HeldFix> withFix(List<HeldFix> held, Fix fix) {
        List<HeldFix> result = new ArrayList<>(held.size() + 1);
        result.addAll(held);
        for (HeldFix h : held) {
            if (h.getPingId().equals(fix.pingId())) {
                return result;
            }
        }
        boolean late = !held.isEmpty() && fix.deviceTime().isBefore(held.getLast().getDeviceTime());
        int at = result.size();
        while (at > 0 && result.get(at - 1).getDeviceTime().isAfter(fix.deviceTime())) {
            at--;
        }
        result.add(at, new HeldFix(fix.pingId(), fix.deviceTime(), fix.lat(), fix.lon(), fix.speedMps(), late));
        return result;
    }

    private boolean canApply(Instant last, List<HeldFix> held) {
        Instant newest = held.getLast().getDeviceTime();
        if (held.size() == 1 && (last == null || !silence(last, newest))) {
            return true; // the usual case: nothing held, and no silence before this fix
        }
        if (held.size() > settings.maxHeld()) {
            return true;
        }
        // The oldest silence not yet filled. Its backlog follows the live fix that ended it, which is not always the
        // first one held: a device can come back for one upload and lose its signal again at once.
        int unfilled = -1;
        Instant previous = last;
        for (int i = 0; i < held.size() && unfilled < 0; i++) {
            if (previous != null && silence(previous, held.get(i).getDeviceTime())) {
                unfilled = i;
            }
            previous = held.get(i).getDeviceTime();
        }
        if (unfilled >= 0) {
            Instant reconnected = newest;
            for (HeldFix h : held.subList(unfilled, held.size())) {
                if (!h.getLate()) {
                    reconnected = h.getDeviceTime();
                    break;
                }
            }
            return !Duration.between(reconnected, newest).minus(settings.holdFor()).isNegative(); // else lost
        }
        // Every silence is filled. A live fix newer than the last one to end a silence shows that its upload is over.
        Instant reconnected = null;
        Instant previousLive = last;
        for (HeldFix h : held) {
            if (!h.getLate()) {
                if (previousLive == null || silence(previousLive, h.getDeviceTime())) {
                    reconnected = h.getDeviceTime();
                }
                previousLive = h.getDeviceTime();
            }
        }
        return reconnected == null || newest.isAfter(reconnected);
    }

    private boolean silence(Instant from, Instant to) {
        return Duration.between(from, to).compareTo(settings.gap()) > 0;
    }

    // ---- The state machine, one fix at a time in device-time order ----

    private void apply(RouteArrivals route, HeldFix fix, List<StopEvent> events) {
        Instant time = fix.getDeviceTime();
        double speed = speedOf(route, fix);
        boolean stopped = speed <= settings.stoppedMps();
        boolean moving = speed > settings.movingMps();

        trackDwell(route, fix, speed, stopped, moving);
        for (StopTracking stop : route.getStops()) {
            double distance = distanceM(fix.getLat(), fix.getLon(), stop.getLat(), stop.getLon());
            switch (stop.getState()) {
                case EN_ROUTE -> {
                    if (distance <= settings.approachM()) {
                        change(route, stop, StopState.APPROACHING, time, distance, events);
                    }
                }
                case APPROACHING -> {
                    if (distance > settings.passedByM()) {
                        change(route, stop, StopState.EN_ROUTE, time, distance, events); // drove past
                    }
                }
                case AT_STOP -> trackDeparture(route, stop, distance, time, stopped, moving, events);
                case DEPARTED -> {
                }
            }
        }
        confirmArrivals(route, time, events);

        route.setLastFixTime(time);
        route.setLastLat(fix.getLat());
        route.setLastLon(fix.getLon());
    }

    /** Where and since when the truck has been stopped, anywhere on its route. */
    private void trackDwell(RouteArrivals route, HeldFix fix, double speed, boolean stopped, boolean moving) {
        if (moving) {
            route.setDwell(null);
            return;
        }
        Instant time = fix.getDeviceTime();
        Dwell dwell = route.getDwell();
        double fromCentre = dwell == null ? 0
                : distanceM(fix.getLat(), fix.getLon(), centreLat(dwell), centreLon(dwell));
        if (dwell != null && fromCentre > settings.jumpM() && silence(dwell.getLastAt(), time)) {
            dwell = null; // seen again after a silence, somewhere else: it moved while it could not be seen
        }
        if (dwell == null) {
            route.setDwell(stopped
                    ? new Dwell(time, time, 1, fix.getLat(), fix.getLon(), 1, speed, fix.getLate())
                    : null);
            return;
        }
        dwell.setLastAt(time);
        dwell.setFixes(dwell.getFixes() + 1);
        dwell.setMaxSpeedMps(Math.max(dwell.getMaxSpeedMps(), speed));
        dwell.setFromBacklog(dwell.getFromBacklog() || fix.getLate());
        if (fromCentre <= settings.jumpM()) {
            dwell.setLatSum(dwell.getLatSum() + fix.getLat());
            dwell.setLonSum(dwell.getLonSum() + fix.getLon());
            dwell.setAveraged(dwell.getAveraged() + 1);
        } else if (dwell.getFixes() - dwell.getAveraged() >= dwell.getAveraged()) {
            // More fixes disagree with the average than agree: the average was the jump. Start it again here.
            dwell.setLatSum(fix.getLat());
            dwell.setLonSum(fix.getLon());
            dwell.setAveraged(1);
        }
    }

    private void confirmArrivals(RouteArrivals route, Instant time, List<StopEvent> events) {
        Dwell dwell = route.getDwell();
        if (dwell == null || dwell.getFixes() < settings.minFixes()) {
            return;
        }
        Duration stoppedFor = Duration.between(dwell.getSince(), time);
        if (stoppedFor.compareTo(settings.dwell()) < 0) {
            return;
        }
        double lat = centreLat(dwell);
        double lon = centreLon(dwell);
        for (StopTracking stop : route.getStops()) {
            StopState state = stop.getState();
            if (state == StopState.AT_STOP || state == StopState.DEPARTED) {
                continue;
            }
            double distance = distanceM(lat, lon, stop.getLat(), stop.getLon());
            boolean outOfSequence = !nextInPlan(route, stop);
            Duration needed = outOfSequence ? settings.outOfSequenceDwell() : settings.dwell();
            if (distance > settings.geofenceM() || stoppedFor.compareTo(needed) < 0) {
                continue;
            }
            // At this stop, so no longer at another stop that is out of reach.
            for (StopTracking other : route.getStops()) {
                double otherDistance = distanceM(lat, lon, other.getLat(), other.getLon());
                if (other.getState() == StopState.AT_STOP && otherDistance > settings.departM()) {
                    depart(route, other, time, otherDistance, events);
                }
            }
            stop.setState(StopState.AT_STOP);
            stop.setArrivedAt(dwell.getSince());
            stop.setLastStoppedAt(time);
            stop.setAwayFixes(0);
            events.add(event(route, stop, state, StopState.AT_STOP, dwell.getSince(), time, distance)
                    .setDwellSeconds(stoppedFor.toMillis() / 1000.0)
                    .setFixCount(dwell.getFixes())
                    .setMaxSpeedMps(dwell.getMaxSpeedMps())
                    .setOutOfSequence(outOfSequence)
                    .setFromBacklog(dwell.getFromBacklog())
                    .build());
        }
    }

    private void trackDeparture(RouteArrivals route, StopTracking stop, double distance, Instant time,
                                boolean stopped, boolean moving, List<StopEvent> events) {
        if (distance <= settings.departM()) {
            stop.setAwayFixes(0);
            if (stopped && stillInTheArrivalDwell(route, stop)) {
                stop.setLastStoppedAt(time);
            }
        } else if (moving) { // a jump while parked is far away but not moving
            stop.setAwayFixes(stop.getAwayFixes() + 1);
            if (stop.getAwayFixes() >= settings.departFixes()) {
                depart(route, stop, time, distance, events);
            }
        }
    }

    /** Whether the truck has stood still since the dwell that confirmed its arrival at this stop began. */
    private static boolean stillInTheArrivalDwell(RouteArrivals route, StopTracking stop) {
        Dwell dwell = route.getDwell();
        return dwell != null && dwell.getSince().equals(stop.getArrivedAt());
    }

    private static void depart(RouteArrivals route, StopTracking stop, Instant confirmedAt, double distance,
                               List<StopEvent> events) {
        Instant left = stop.getLastStoppedAt() != null ? stop.getLastStoppedAt() : stop.getArrivedAt();
        stop.setState(StopState.DEPARTED);
        stop.setDepartedAt(left);
        stop.setAwayFixes(0);
        events.add(event(route, stop, StopState.AT_STOP, StopState.DEPARTED, left, confirmedAt, distance)
                .setDwellSeconds(Duration.between(stop.getArrivedAt(), left).toMillis() / 1000.0)
                .build());
    }

    private static void change(RouteArrivals route, StopTracking stop, StopState to, Instant time, double distance,
                               List<StopEvent> events) {
        StopState from = stop.getState();
        stop.setState(to);
        events.add(event(route, stop, from, to, time, time, distance).build());
    }

    private static StopEvent.Builder event(RouteArrivals route, StopTracking stop, StopState from, StopState to,
                                           Instant at, Instant confirmedAt, double distance) {
        return StopEvent.newBuilder()
                .setEventId("%s/%d/%s/%s/%d".formatted(route.getRouteId(), route.getPlanVersion(), stop.getStopId(),
                        to, at.toEpochMilli()))
                .setRouteId(route.getRouteId())
                .setTruckId(route.getTruckId())
                .setPlanVersion(route.getPlanVersion())
                .setStopId(stop.getStopId())
                .setSequence(stop.getSequence())
                .setState(to)
                .setPreviousState(from)
                .setEventTime(at)
                .setConfirmedTime(confirmedAt)
                .setDistanceM(distance)
                .setDetector(DETECTOR)
                .setPlannedDwellSeconds(stop.getPlannedDwellSeconds());
    }

    /**
     * Whether a stop not yet arrived at is next in the plan: the first such stop, or the first after the furthest
     * stop arrived at. A driver who skips a stop may come back for it (two stops swapped), or may not (a stop
     * cancelled, or missed here); either way the stop after it has not become out of sequence.
     */
    private static boolean nextInPlan(RouteArrivals route, StopTracking stop) {
        int furthest = Integer.MIN_VALUE;
        for (StopTracking other : route.getStops()) {
            if (arrived(other)) {
                furthest = Math.max(furthest, other.getSequence());
            }
        }
        StopTracking first = null;
        StopTracking firstAfterFurthest = null;
        for (StopTracking other : route.getStops()) { // in plan order
            if (arrived(other)) {
                continue;
            }
            if (first == null) {
                first = other;
            }
            if (firstAfterFurthest == null && other.getSequence() > furthest) {
                firstAfterFurthest = other;
            }
        }
        return stop == first || stop == firstAfterFurthest;
    }

    private static boolean arrived(StopTracking stop) {
        return stop.getState() == StopState.AT_STOP || stop.getState() == StopState.DEPARTED;
    }

    // ---- Plan changes, speed, geometry ----

    /** The route's state for this plan version. A new version keeps the state of every stop still in the plan. */
    private static RouteArrivals forPlan(RouteArrivals state, RoutePlan plan) {
        if (state != null && state.getPlanVersion() == plan.getVersion()) {
            return state;
        }
        Map<String, StopTracking> before = new HashMap<>();
        if (state != null) {
            state.getStops().forEach(stop -> before.put(stop.getStopId(), stop));
        }
        List<StopTracking> stops = new ArrayList<>();
        plan.getStops().stream().sorted(Comparator.comparingInt(PlannedStop::getSequence)).forEach(planned -> {
            StopTracking stop = before.get(planned.getStopId());
            if (stop == null) {
                stop = StopTracking.newBuilder().setStopId(planned.getStopId()).setSequence(planned.getSequence())
                        .setLat(0).setLon(0).setState(StopState.EN_ROUTE).build();
            }
            stop.setSequence(planned.getSequence());
            stop.setLat(planned.getLocation().getLat());
            stop.setLon(planned.getLocation().getLon());
            stop.setPlannedDwellSeconds(planned.getPlannedDwellSeconds());
            stops.add(stop);
        });
        return RouteArrivals.newBuilder()
                .setRouteId(plan.getRouteId())
                .setTruckId(plan.getTruckId())
                .setPlanVersion(plan.getVersion())
                .setLastFixTime(state == null ? null : state.getLastFixTime())
                .setLastLat(state == null ? null : state.getLastLat())
                .setLastLon(state == null ? null : state.getLastLon())
                .setLateFixes(state == null ? 0 : state.getLateFixes())
                .setHeld(state == null ? new ArrayList<>() : state.getHeld())
                .setDwell(state == null ? null : state.getDwell())
                .setStops(stops)
                .build();
    }

    /**
     * The device's speed. Without one, the speed from the previous fix: noisy at short intervals, so a device that
     * reports no speed gets fewer arrivals confirmed, never more.
     */
    private static double speedOf(RouteArrivals route, HeldFix fix) {
        if (fix.getSpeedMps() != null) {
            return fix.getSpeedMps();
        }
        if (route.getLastFixTime() == null) {
            return 0;
        }
        double seconds = Duration.between(route.getLastFixTime(), fix.getDeviceTime()).toMillis() / 1000.0;
        return seconds <= 0 ? 0
                : distanceM(route.getLastLat(), route.getLastLon(), fix.getLat(), fix.getLon()) / seconds;
    }

    private static double centreLat(Dwell dwell) {
        return dwell.getLatSum() / dwell.getAveraged();
    }

    private static double centreLon(Dwell dwell) {
        return dwell.getLonSum() / dwell.getAveraged();
    }

    /** Equirectangular distance: exact enough over the few kilometres it is used for, and cheap. */
    static double distanceM(double lat1, double lon1, double lat2, double lon2) {
        double x = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        double y = Math.toRadians(lat2 - lat1);
        return Math.sqrt(x * x + y * y) * EARTH_RADIUS_M;
    }
}
