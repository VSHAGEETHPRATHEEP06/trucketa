package io.github.vshageethpratheep06.trucketa.tracking;

import java.time.Instant;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;

/** Test data. */
public final class Pings {

    public static final Instant T0 = Instant.parse("2026-12-11T08:00:00Z");

    private Pings() {
    }

    public static GpsPing ping(String pingId, String routeId, Instant deviceTime, double lat, double lon) {
        return ping(pingId, routeId, deviceTime, lat, lon, 10.0);
    }

    public static GpsPing ping(String pingId, String routeId, Instant deviceTime, double lat, double lon,
                               double speedMps) {
        return GpsPing.newBuilder()
                .setPingId(pingId)
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setDeviceTime(deviceTime)
                .setReceivedTime(deviceTime.plusMillis(300))
                .setLat(lat)
                .setLon(lon)
                .setSpeedMps(speedMps)
                .build();
    }
}
