package io.github.vshageethpratheep06.trucketa.api.views;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;

/**
 * What the API returns and what Redis stores: plain records, so the public JSON does not change when an Avro
 * schema gains a field.
 */
public final class RouteViews {

    private RouteViews() {
    }

    public record Point(double lat, double lon) {
    }

    public record PlannedStop(String stopId, int sequence, double lat, double lon) {
    }

    public record Plan(String routeId, String truckId, int version, LocalDate serviceDate, Point depot,
                       List<PlannedStop> stops, boolean returnsToDepot) {
    }

    /**
     * @param eta         the naive ETA: distance left at the truck's recent speed (etaModel)
     * @param historyEta  from travel-time history, times how fast this truck has been against it, with dwells as
     *                    long as stops really take (ADR 0015 and ADR 0016); null until a travel-time model has been
     *                    published
     * @param windowStart the delivery window around the history ETA, calibrated to hold 90% of arrivals (ADR 0017);
     *                    null until windows have been calibrated
     * @param windowEnd   the end of that window
     */
    public record StopEta(String stopId, int sequence, boolean passed, double distanceRemainingM, Instant eta,
                          Instant historyEta, Instant windowStart, Instant windowEnd) {
    }

    /** @param travelTimesVersion the build of the travel-time model behind the history ETAs, if any */
    public record Progress(String routeId, String truckId, int planVersion, Instant deviceTime, double lat, double lon,
                           double distanceAlongM, double routeLengthM, boolean offRoute, double speedEstimateMps,
                           String status, List<StopEta> stops, String etaModel, String travelTimesVersion) {
    }

    /**
     * A change of one stop's state, as arrival detection in tracking-streams reports it on stop-events (ADR 0009).
     *
     * @param state         EN_ROUTE, APPROACHING, AT_STOP (a confirmed arrival) or DEPARTED
     * @param eventTime     device time of the change itself: when the truck stopped, or its last stopped fix
     * @param confirmedTime device time of the fix that confirmed it
     */
    public record StopChange(String eventId, String routeId, int planVersion, String stopId, int sequence,
                             String state, Instant eventTime, Instant confirmedTime, boolean outOfSequence) {
    }

    /**
     * Where a route's truck is with one stop: the latest state, and when the truck arrived and left.
     *
     * @param updatedAt device time at which the latest change was confirmed
     * @param eventId   the latest change, so a change delivered twice is recognised
     */
    public record StopStatus(String routeId, String stopId, int sequence, int planVersion, String state,
                             Instant arrivedAt, Instant departedAt, boolean outOfSequence, Instant updatedAt,
                             String eventId) {

        /** The status after {@code change}; {@code previous} is null before the stop's first change. */
        public static StopStatus after(StopStatus previous, StopChange change) {
            boolean arrival = change.state().equals("AT_STOP");
            boolean departure = change.state().equals("DEPARTED");
            return new StopStatus(change.routeId(), change.stopId(), change.sequence(), change.planVersion(),
                    change.state(),
                    arrival ? change.eventTime() : previous == null ? null : previous.arrivedAt(),
                    departure ? change.eventTime() : previous == null ? null : previous.departedAt(),
                    arrival ? change.outOfSequence() : previous != null && previous.outOfSequence(),
                    change.confirmedTime(), change.eventId());
        }
    }

    /**
     * A message to the customer of one stop, as the notifier sent it (ADR 0018).
     *
     * @param notificationId routeId/stopId/kind/deviceTime: a message has the same id however often it is derived
     * @param sequence       1 for the stop's first message, then 2, 3 and so on
     * @param kind           WINDOW (the first window), WINDOW_CHANGED or ARRIVED
     * @param deviceTime     device time of the update behind the message
     * @param windowStart    the window told, rounded out to whole minutes; null for ARRIVED
     * @param previousStart  WINDOW_CHANGED: the window told before this one
     * @param arrivedAt      ARRIVED: when the truck stopped at the stop
     */
    public record CustomerNotification(String notificationId, String routeId, int planVersion, String stopId,
                                       int sequence, String kind, Instant deviceTime, Instant windowStart,
                                       Instant windowEnd, Instant previousStart, Instant previousEnd,
                                       Instant arrivedAt) {
    }

    /**
     * A route as the map shows it: its plan, its latest progress if any, its stops' states in plan order, and what
     * the customers of its stops have been told, oldest first.
     */
    public record Route(Plan plan, Progress progress, List<StopStatus> stops,
                        List<CustomerNotification> notifications) {
    }

    public static Plan of(RoutePlan plan) {
        return new Plan(plan.getRouteId(), plan.getTruckId(), plan.getVersion(), plan.getServiceDate(),
                new Point(plan.getDepot().getLat(), plan.getDepot().getLon()),
                plan.getStops().stream()
                        .map(s -> new PlannedStop(s.getStopId(), s.getSequence(),
                                s.getLocation().getLat(), s.getLocation().getLon()))
                        .sorted(java.util.Comparator.comparingInt(PlannedStop::sequence))
                        .toList(),
                plan.getReturnsToDepot());
    }

    public static Progress of(RouteProgress progress) {
        return new Progress(progress.getRouteId(), progress.getTruckId(), progress.getPlanVersion(),
                progress.getDeviceTime(), progress.getLat(), progress.getLon(), progress.getDistanceAlongM(),
                progress.getRouteLengthM(), progress.getOffRoute(), progress.getSpeedEstimateMps(),
                progress.getStatus().name(),
                progress.getStops().stream()
                        .map(s -> new StopEta(s.getStopId(), s.getSequence(), s.getPassed(),
                                s.getDistanceRemainingM(), s.getEta(), s.getHistoryEta(), s.getWindowStart(),
                                s.getWindowEnd()))
                        .toList(),
                progress.getEtaModel(), progress.getTravelTimesVersion());
    }

    public static CustomerNotification of(Notification notification) {
        return new CustomerNotification(notification.getNotificationId(), notification.getRouteId(),
                notification.getPlanVersion(), notification.getStopId(), notification.getSequence(),
                notification.getKind().name(), notification.getDeviceTime(), notification.getWindowStart(),
                notification.getWindowEnd(), notification.getPreviousStart(), notification.getPreviousEnd(),
                notification.getArrivedAt());
    }

    public static StopChange of(StopEvent event) {
        return new StopChange(event.getEventId(), event.getRouteId(), event.getPlanVersion(), event.getStopId(),
                event.getSequence(), event.getState().name(), event.getEventTime(), event.getConfirmedTime(),
                event.getOutOfSequence());
    }
}
