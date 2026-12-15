package io.github.vshageethpratheep06.trucketa.tracking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;

/** Test routes built in metres north/east of a depot. */
public final class Plans {

    public static final double DEPOT_LAT = 6.9271;
    public static final double DEPOT_LON = 79.8612;
    private static final double METRES_PER_DEGREE = 6_371_008.8 * Math.PI / 180;

    private Plans() {
    }

    public static LatLon at(double northM, double eastM) {
        return new LatLon(DEPOT_LAT + northM / METRES_PER_DEGREE,
                DEPOT_LON + eastM / (METRES_PER_DEGREE * Math.cos(Math.toRadians(DEPOT_LAT))));
    }

    /**
     * Depot → S1 (1 km north) → S2 (1 km north, 1 km east) → depot. Legs of 1000 m, 1000 m and 1414 m;
     * planned speed 10 m/s; 120 s dwell per stop.
     */
    public static RoutePlan square() {
        return plan("R-1", at(1000, 0), at(1000, 1000));
    }

    /**
     * Depot → S1 (2 km north) → S2 (2 km north, 200 m east) → depot. The return leg runs within 50 m of the
     * first leg, so a fix near the first leg can be closer to the return leg.
     */
    public static RoutePlan crossing() {
        return plan("R-X", at(2000, 0), at(2000, 200));
    }

    public static RoutePlan plan(String routeId, LatLon... stops) {
        List<PlannedStop> planned = new ArrayList<>();
        for (int i = 0; i < stops.length; i++) {
            planned.add(new PlannedStop("S" + (i + 1), i + 1, stops[i], 120));
        }
        return RoutePlan.newBuilder()
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setVersion(1)
                .setServiceDate(LocalDate.of(2026, 12, 11))
                .setDepot(at(0, 0))
                .setStops(planned)
                .setReturnsToDepot(true)
                .setPlannedSpeedMps(10.0)
                .build();
    }

    public static RoutePosition position(String routeId, Instant deviceTime, double northM, double eastM) {
        LatLon point = at(northM, eastM);
        return RoutePosition.newBuilder()
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setLat(point.getLat())
                .setLon(point.getLon())
                .setSpeedMps(10.0)
                .setDeviceTime(deviceTime)
                .setLastPingId(routeId + "@" + deviceTime)
                .setPingCount(1)
                .setOutOfOrderCount(0)
                .setReceivedTime(deviceTime.plusMillis(300))
                .build();
    }
}
