package io.github.vshageethpratheep06.trucketa.tracking.domain;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;

/**
 * Folds GPS fixes into the latest position of a route, by event time (the device clock).
 *
 * <p>Fixes reach Kafka out of order: a device that loses signal uploads its backlog after its live fix.
 * A late fix is counted but never moves the truck backwards. Pure function, no framework types, so the
 * rule can be tested without Kafka.
 */
public final class PositionTracker {

    private PositionTracker() {
    }

    /**
     * @param current the route's position so far, or {@code null} before its first fix
     * @param ping    the next fix, in the order it arrived. Device resends were dropped before (ADR 0013); a copy
     *                that came later than that is counted like any fix that is not newer than the position.
     * @return the new position
     */
    public static RoutePosition apply(RoutePosition current, GpsPing ping) {
        if (current == null) {
            return RoutePosition.newBuilder()
                    .setRouteId(ping.getRouteId())
                    .setTruckId(ping.getTruckId())
                    .setLat(ping.getLat())
                    .setLon(ping.getLon())
                    .setSpeedMps(ping.getSpeedMps())
                    .setDeviceTime(ping.getDeviceTime())
                    .setLastPingId(ping.getPingId())
                    .setPingCount(1)
                    .setOutOfOrderCount(0)
                    .setReceivedTime(ping.getReceivedTime())
                    .build();
        }
        if (!ping.getDeviceTime().isAfter(current.getDeviceTime())) {
            return RoutePosition.newBuilder(current)
                    .setPingCount(current.getPingCount() + 1)
                    .setOutOfOrderCount(current.getOutOfOrderCount() + 1)
                    .build();
        }
        return RoutePosition.newBuilder(current)
                .setTruckId(ping.getTruckId())
                .setLat(ping.getLat())
                .setLon(ping.getLon())
                .setSpeedMps(ping.getSpeedMps())
                .setDeviceTime(ping.getDeviceTime())
                .setLastPingId(ping.getPingId())
                .setPingCount(current.getPingCount() + 1)
                .setReceivedTime(ping.getReceivedTime())
                .build();
    }
}
