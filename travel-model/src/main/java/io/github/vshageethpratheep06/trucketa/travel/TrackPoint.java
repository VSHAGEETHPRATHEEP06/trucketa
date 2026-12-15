package io.github.vshageethpratheep06.trucketa.travel;

import java.time.Instant;

/** A fix of a route's track: where the truck was at a device time. */
public record TrackPoint(Instant time, double lat, double lon) {

    private static final double EARTH_RADIUS_M = 6_371_008.8;

    /** Great-circle distance, in metres. */
    public double distanceTo(TrackPoint other) {
        return distanceM(lat, lon, other.lat, other.lon);
    }

    public static double distanceM(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.sqrt(a));
    }
}
