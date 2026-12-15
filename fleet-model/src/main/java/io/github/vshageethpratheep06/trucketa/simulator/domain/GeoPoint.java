package io.github.vshageethpratheep06.trucketa.simulator.domain;

/** A point on a spherical Earth. Accurate enough for city-scale legs of a few kilometres. */
public record GeoPoint(double lat, double lon) {

    static final double EARTH_RADIUS_M = 6_371_008.8;

    public double distanceTo(GeoPoint other) {
        double dLat = Math.toRadians(other.lat - lat);
        double dLon = Math.toRadians(other.lon - lon);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(other.lat)) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.sqrt(a));
    }

    /** Initial bearing to {@code other}, degrees clockwise from north, in [0, 360). */
    public double bearingTo(GeoPoint other) {
        double phi1 = Math.toRadians(lat);
        double phi2 = Math.toRadians(other.lat);
        double dLon = Math.toRadians(other.lon - lon);
        double y = Math.sin(dLon) * Math.cos(phi2);
        double x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLon);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    /** Moves {@code metres} along the straight line to {@code target}, stopping at the target. */
    public GeoPoint moveTowards(GeoPoint target, double metres) {
        double distance = distanceTo(target);
        if (distance == 0 || metres >= distance) {
            return target;
        }
        double f = metres / distance;
        return new GeoPoint(lat + (target.lat - lat) * f, lon + (target.lon - lon) * f);
    }

    public GeoPoint offsetMetres(double north, double east) {
        double dLat = Math.toDegrees(north / EARTH_RADIUS_M);
        double dLon = Math.toDegrees(east / (EARTH_RADIUS_M * Math.cos(Math.toRadians(lat))));
        return new GeoPoint(lat + dLat, lon + dLon);
    }
}
