package io.github.vshageethpratheep06.trucketa.notification;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.RouteNotifications;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopNotifications;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;

/**
 * What the customer of each stop is told, and when (ADR 0018).
 *
 * <ul>
 *   <li><b>{@code WINDOW}:</b> the stop's delivery window (ADR 0017), once the truck is on its way: once it has
 *       driven part of its route, so that a truck still waiting at the depot does not start the clock.</li>
 *   <li><b>{@code WINDOW_CHANGED}:</b> the window told stands while the current window stays within it, give or
 *       take the tolerance at either end. The current window is calibrated to hold the arrival 9 times in 10, with
 *       5% of arrivals before it and 5% after it; so while it stays within the tolerance of the window told, the
 *       truck is unlikely to come more than the tolerance outside that window. Once it reaches further, the current
 *       window is told, but no sooner than the minimum interval after the stop's previous window. Until then the
 *       change waits, and it is told then only if it still stands.</li>
 *   <li><b>{@code ARRIVED}:</b> at the first confirmed arrival at the stop ({@code AT_STOP}, ADR 0009), never on
 *       approach. Nothing more is told for the stop after it.</li>
 * </ul>
 *
 * <p>Windows are told rounded out to whole minutes. A message's id is made of the route, the stop, the kind and the
 * device time of the update behind it, and nothing here reads a clock: the same updates give the same messages with
 * the same ids, so a copy can be recognised by whoever sends them on. The state changes only when a message is sent.
 */
public final class Notifier {

    /**
     * @param tolerance   how far the current window may reach outside the window told, at either end, before the
     *                    customer is told again
     * @param minInterval the least device time between two windows told for the same stop
     * @param roundTo     windows are told rounded out to a multiple of this
     */
    public record Settings(Duration tolerance, Duration minInterval, Duration roundTo) {

        public Settings {
            if (tolerance.isNegative() || minInterval.isNegative()) {
                throw new IllegalArgumentException("The tolerance and the minimum interval cannot be negative");
            }
            if (roundTo.isNegative() || roundTo.isZero()) {
                throw new IllegalArgumentException("Windows must be rounded to a positive duration");
            }
        }

        /** The settings scored in the notification evaluation (ADR 0018). */
        public static Settings defaults() {
            return new Settings(Duration.ofMinutes(5), Duration.ofMinutes(5), Duration.ofMinutes(1));
        }
    }

    /**
     * @param state         the route's state after the update: the same instance as before if nothing was sent,
     *                      and null for a route that has never had a message
     * @param notifications the messages the update caused, in stop order
     */
    public record Result(RouteNotifications state, List<Notification> notifications) {

        static Result unchanged(RouteNotifications state) {
            return new Result(state, List.of());
        }
    }

    private final Settings settings;

    public Notifier(Settings settings) {
        this.settings = settings;
    }

    public Settings settings() {
        return settings;
    }

    /** Tells the windows that a route's latest progress calls for. */
    public Result onProgress(RouteNotifications state, RouteProgress progress) {
        if (progress.getStatus() != RouteStatus.IN_PROGRESS) {
            return Result.unchanged(state);
        }
        Instant now = progress.getDeviceTime();
        boolean onItsWay = progress.getDrivenSeconds() > 0;
        RouteNotifications next = null; // a copy, made at the first message
        List<Notification> sent = new ArrayList<>();
        for (StopProgress stop : progress.getStops()) {
            if (stop.getPassed() || stop.getWindowStart() == null || stop.getWindowEnd() == null) {
                continue;
            }
            StopNotifications told = find(next == null ? state : next, stop.getStopId());
            NotificationKind kind;
            if (told != null && told.getArrived()) {
                continue;
            } else if (told == null || told.getToldStart() == null) {
                if (!onItsWay) {
                    continue;
                }
                kind = NotificationKind.WINDOW;
            } else if (outsideTolerance(stop, told)) {
                if (now.isBefore(told.getToldAt().plus(settings.minInterval()))) {
                    continue; // waits for the rate limit, and is looked at again on every update
                }
                kind = NotificationKind.WINDOW_CHANGED;
            } else {
                continue;
            }

            if (next == null) {
                next = copy(state, progress.getRouteId());
            }
            StopNotifications stopState = findOrAdd(next, stop.getStopId());
            Instant start = floor(stop.getWindowStart());
            Instant end = ceil(stop.getWindowEnd());
            sent.add(message(progress.getRouteId(), progress.getPlanVersion(), stopState, kind, now)
                    .setWindowStart(start)
                    .setWindowEnd(end)
                    .setPreviousStart(stopState.getToldStart())
                    .setPreviousEnd(stopState.getToldEnd())
                    .setTravelTimesVersion(progress.getTravelTimesVersion())
                    .build());
            stopState.setSent(stopState.getSent() + 1);
            stopState.setToldStart(start);
            stopState.setToldEnd(end);
            stopState.setToldAt(now);
            touch(next, now);
        }
        return next == null ? Result.unchanged(state) : new Result(next, sent);
    }

    /** Tells the arrival at a stop, the first time it is confirmed. */
    public Result onStopEvent(RouteNotifications state, StopEvent event) {
        if (event.getState() != StopState.AT_STOP) {
            return Result.unchanged(state);
        }
        StopNotifications told = find(state, event.getStopId());
        if (told != null && told.getArrived()) {
            return Result.unchanged(state); // a later arrival at the same stop, or the same one again
        }
        RouteNotifications next = copy(state, event.getRouteId());
        StopNotifications stopState = findOrAdd(next, event.getStopId());
        Instant now = event.getConfirmedTime();
        Notification arrived = message(event.getRouteId(), event.getPlanVersion(), stopState,
                NotificationKind.ARRIVED, now)
                .setArrivedAt(event.getEventTime())
                .build();
        stopState.setSent(stopState.getSent() + 1);
        stopState.setArrived(true);
        touch(next, now);
        return new Result(next, List.of(arrived));
    }

    /** Whether a route has had no message for {@code retention} before {@code now}, so its state can go. */
    public static boolean quietSince(RouteNotifications state, Instant now, Duration retention) {
        return state.getUpdatedAt().isBefore(now.minus(retention));
    }

    /** {@code routeId/stopId/kind/deviceTime}, the same whenever the same update causes the message. */
    public static String notificationId(String routeId, String stopId, NotificationKind kind, Instant deviceTime) {
        return routeId + "/" + stopId + "/" + kind + "/" + deviceTime;
    }

    private boolean outsideTolerance(StopProgress stop, StopNotifications told) {
        return stop.getWindowStart().isBefore(told.getToldStart().minus(settings.tolerance()))
                || stop.getWindowEnd().isAfter(told.getToldEnd().plus(settings.tolerance()));
    }

    private static Notification.Builder message(String routeId, int planVersion, StopNotifications stop,
                                                NotificationKind kind, Instant deviceTime) {
        return Notification.newBuilder()
                .setNotificationId(notificationId(routeId, stop.getStopId(), kind, deviceTime))
                .setRouteId(routeId)
                .setPlanVersion(planVersion)
                .setStopId(stop.getStopId())
                .setSequence(stop.getSent() + 1)
                .setKind(kind)
                .setDeviceTime(deviceTime);
    }

    private Instant floor(Instant time) {
        long step = settings.roundTo().toMillis();
        return Instant.ofEpochMilli(Math.floorDiv(time.toEpochMilli(), step) * step);
    }

    private Instant ceil(Instant time) {
        long step = settings.roundTo().toMillis();
        return Instant.ofEpochMilli(Math.ceilDiv(time.toEpochMilli(), step) * step);
    }

    /**
     * A copy to change. Stop by stop: Avro's own deep copy of the whole record would look the nested record's class
     * up by name, which Avro allows only for classes it has been told to trust.
     */
    private static RouteNotifications copy(RouteNotifications state, String routeId) {
        List<StopNotifications> stops = new ArrayList<>();
        if (state != null) {
            state.getStops().forEach(stop -> stops.add(StopNotifications.newBuilder(stop).build()));
        }
        return RouteNotifications.newBuilder()
                .setRouteId(routeId)
                .setUpdatedAt(state == null ? Instant.EPOCH : state.getUpdatedAt())
                .setStops(stops)
                .build();
    }

    private static void touch(RouteNotifications state, Instant deviceTime) {
        if (deviceTime.isAfter(state.getUpdatedAt())) {
            state.setUpdatedAt(deviceTime);
        }
    }

    private static StopNotifications find(RouteNotifications state, String stopId) {
        if (state != null) {
            for (StopNotifications stop : state.getStops()) {
                if (stop.getStopId().equals(stopId)) {
                    return stop;
                }
            }
        }
        return null;
    }

    private static StopNotifications findOrAdd(RouteNotifications state, String stopId) {
        StopNotifications stop = find(state, stopId);
        if (stop == null) {
            stop = StopNotifications.newBuilder().setStopId(stopId).setSent(0).build();
            state.getStops().add(stop);
        }
        return stop;
    }
}
