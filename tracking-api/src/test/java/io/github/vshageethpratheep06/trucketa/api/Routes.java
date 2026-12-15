package io.github.vshageethpratheep06.trucketa.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.api.views.RouteViews;
import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;

/** Test plans and progress: one depot, two stops, given out of sequence order on purpose. */
public final class Routes {

    public static final Instant T0 = Instant.parse("2026-12-11T08:00:00Z");

    private Routes() {
    }

    public static RoutePlan plan(String routeId) {
        return RoutePlan.newBuilder()
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setVersion(1)
                .setServiceDate(LocalDate.of(2026, 12, 11))
                .setDepot(new LatLon(6.9271, 79.8612))
                .setStops(List.of(
                        new PlannedStop(routeId + "-S02", 2, new LatLon(6.9400, 79.8700), 120),
                        new PlannedStop(routeId + "-S01", 1, new LatLon(6.9350, 79.8612), 120)))
                .setReturnsToDepot(true)
                .setPlannedSpeedMps(10.0)
                .build();
    }

    /** Progress {@code secondsIn} seconds after {@link #T0}; the second stop has no ETA yet. */
    public static RouteProgress progress(String routeId, long secondsIn) {
        Instant deviceTime = T0.plusSeconds(secondsIn);
        return RouteProgress.newBuilder()
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setPlanVersion(1)
                .setDeviceTime(deviceTime)
                .setLat(6.9300)
                .setLon(79.8612)
                .setDistanceAlongM(secondsIn * 10.0)
                .setRouteLengthM(3_000)
                .setOffRouteM(4.0)
                .setOffRoute(false)
                .setSpeedEstimateMps(10.0)
                .setStatus(RouteStatus.IN_PROGRESS)
                .setStops(List.of(
                        new StopProgress(routeId + "-S01", 1, false, 900.0, deviceTime.plusSeconds(90),
                                deviceTime.plusSeconds(120), null, deviceTime.plusSeconds(60),
                                deviceTime.plusSeconds(240)),
                        new StopProgress(routeId + "-S02", 2, false, 1_900.0, null, null, null, null, null)))
                .setEtaModel("naive-v1")
                .setTravelTimesVersion("2026-12-10T22:30:00Z")
                .setReceivedTime(deviceTime.plusMillis(300))
                .build();
    }

    /**
     * A change of stop {@code routeId-S0<n>} to {@code state}, confirmed {@code secondsIn} seconds after {@link #T0}.
     * An arrival happened 60 s before it was confirmed, a departure 5 s before.
     */
    public static StopEvent stopEvent(String routeId, int n, StopState state, long secondsIn) {
        Instant confirmed = T0.plusSeconds(secondsIn);
        Instant at = switch (state) {
            case AT_STOP -> confirmed.minusSeconds(60);
            case DEPARTED -> confirmed.minusSeconds(5);
            default -> confirmed;
        };
        StopState previous = switch (state) {
            case APPROACHING -> StopState.EN_ROUTE;
            case AT_STOP, EN_ROUTE -> StopState.APPROACHING;
            case DEPARTED -> StopState.AT_STOP;
        };
        String stopId = routeId + "-S0" + n;
        return StopEvent.newBuilder()
                .setEventId("%s/1/%s/%s/%d".formatted(routeId, stopId, state, at.toEpochMilli()))
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setPlanVersion(1)
                .setStopId(stopId)
                .setSequence(n)
                .setState(state)
                .setPreviousState(previous)
                .setEventTime(at)
                .setConfirmedTime(confirmed)
                .setDistanceM(12.0)
                .build();
    }

    /**
     * Message {@code sequence} to the customer of stop {@code routeId-S0<n>}, from an update {@code secondsIn}
     * seconds after {@link #T0}: a window from 10 to 20 minutes after it, or an arrival 60 s before it.
     */
    public static Notification notification(String routeId, int n, NotificationKind kind, int sequence,
                                            long secondsIn) {
        Instant at = T0.plusSeconds(secondsIn);
        String stopId = routeId + "-S0" + n;
        Notification.Builder message = Notification.newBuilder()
                .setNotificationId(routeId + "/" + stopId + "/" + kind + "/" + at)
                .setRouteId(routeId)
                .setPlanVersion(1)
                .setStopId(stopId)
                .setSequence(sequence)
                .setKind(kind)
                .setDeviceTime(at);
        if (kind == NotificationKind.ARRIVED) {
            message.setArrivedAt(at.minusSeconds(60));
        } else {
            message.setWindowStart(at.plusSeconds(600)).setWindowEnd(at.plusSeconds(1200))
                    .setTravelTimesVersion("2026-12-10T22:30:00Z");
        }
        return message.build();
    }

    public static RouteViews.CustomerNotification notificationView(String routeId, int n, NotificationKind kind,
                                                                   int sequence, long secondsIn) {
        return RouteViews.of(notification(routeId, n, kind, sequence, secondsIn));
    }

    public static RouteViews.StopChange stopChange(String routeId, int n, StopState state, long secondsIn) {
        return RouteViews.of(stopEvent(routeId, n, state, secondsIn));
    }

    public static RouteViews.Plan planView(String routeId) {
        return RouteViews.of(plan(routeId));
    }

    public static RouteViews.Progress progressView(String routeId, long secondsIn) {
        return RouteViews.of(progress(routeId, secondsIn));
    }
}
