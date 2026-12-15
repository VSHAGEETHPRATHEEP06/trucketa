package io.github.vshageethpratheep06.trucketa.loadtest;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.simulator.domain.GeoPoint;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice.Fix;

/**
 * The ingest API's request bodies, written by hand: thousands a second, without a JSON library in the load
 * generator's way. The fields are those of the ingest API's {@code RoutePlanRequest} and {@code PingBatch}.
 */
final class Json {

    private Json() {
    }

    /** A route plan for {@code POST /v1/route-plans}, with stop ids and dwells as the fleet simulator sends them. */
    static String plan(String routeId, String truckId, LocalDate serviceDate, GeoPoint depot, List<GeoPoint> stops,
                       Duration plannedDwell, double plannedSpeedMps) {
        StringBuilder json = new StringBuilder(256 + stops.size() * 128);
        json.append("{\"routeId\":").append(string(routeId))
                .append(",\"truckId\":").append(string(truckId))
                .append(",\"version\":1")
                .append(",\"serviceDate\":\"").append(serviceDate).append('"')
                .append(",\"depot\":{\"lat\":").append(number(depot.lat()))
                .append(",\"lon\":").append(number(depot.lon())).append('}')
                .append(",\"stops\":[");
        for (int s = 0; s < stops.size(); s++) {
            GeoPoint stop = stops.get(s);
            json.append(s == 0 ? "" : ",")
                    .append("{\"stopId\":").append(string("%s-S%02d".formatted(routeId, s + 1)))
                    .append(",\"sequence\":").append(s + 1)
                    .append(",\"lat\":").append(number(stop.lat()))
                    .append(",\"lon\":").append(number(stop.lon()))
                    .append(",\"plannedDwellSeconds\":").append(plannedDwell.toSeconds())
                    .append('}');
        }
        return json.append("],\"returnsToDepot\":true,\"plannedSpeedMps\":").append(number(plannedSpeedMps))
                .append('}').toString();
    }

    /** A batch of fixes for {@code POST /v1/pings}. */
    static String pings(List<Fix> fixes) {
        StringBuilder json = new StringBuilder(16 + fixes.size() * 256);
        json.append("{\"pings\":[");
        for (int i = 0; i < fixes.size(); i++) {
            Fix fix = fixes.get(i);
            json.append(i == 0 ? "" : ",")
                    .append("{\"pingId\":").append(string(fix.pingId()))
                    .append(",\"routeId\":").append(string(fix.routeId()))
                    .append(",\"truckId\":").append(string(fix.truckId()))
                    .append(",\"deviceTime\":\"").append(fix.deviceTime()).append('"')
                    .append(",\"lat\":").append(number(fix.lat()))
                    .append(",\"lon\":").append(number(fix.lon()))
                    .append(",\"speedMps\":").append(number(fix.speedMps()))
                    .append(",\"headingDeg\":").append(number(fix.headingDeg()))
                    .append(",\"accuracyM\":").append(number(fix.accuracyM()))
                    .append('}');
        }
        return json.append("]}").toString();
    }

    private static String number(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("JSON has no " + value);
        }
        return Double.toString(value);
    }

    private static String string(String value) {
        StringBuilder json = new StringBuilder(value.length() + 2).append('"');
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        json.append("\\u%04x".formatted((int) c));
                    } else {
                        json.append(c);
                    }
                }
            }
        }
        return json.append('"').toString();
    }
}
