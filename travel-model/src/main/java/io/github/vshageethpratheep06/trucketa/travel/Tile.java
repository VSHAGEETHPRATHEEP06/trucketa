package io.github.vshageethpratheep06.trucketa.travel;

/**
 * A square of the map: a Web Mercator tile at zoom {@value #ZOOM}, as in every web map's tile URLs. About 600 m
 * across in Colombo, less towards the poles. A segment of travel-time history is a tile, not a road (ADR 0015): the
 * simulated trucks drive straight legs, and a tile needs no map matching.
 */
public record Tile(int x, int y) {

    public static final int ZOOM = 16;
    private static final int SIZE = 1 << ZOOM;
    private static final String PREFIX = ZOOM + "/";

    public Tile {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE) {
            throw new IllegalArgumentException("No tile " + x + "/" + y + " at zoom " + ZOOM);
        }
    }

    public static Tile of(double lat, double lon) {
        double latRad = Math.toRadians(lat);
        int x = (int) Math.floor((lon + 180) / 360 * SIZE);
        int y = (int) Math.floor((1 - Math.log(Math.tan(latRad) + 1 / Math.cos(latRad)) / Math.PI) / 2 * SIZE);
        return new Tile(Math.clamp(x, 0, SIZE - 1), Math.clamp(y, 0, SIZE - 1));
    }

    /** The tile's id, {@code zoom/x/y} as in a tile URL: {@code 16/47306/31503}. */
    public String id() {
        return PREFIX + x + "/" + y;
    }

    public static Tile parse(String id) {
        String[] parts = id.split("/");
        if (parts.length != 3 || !parts[0].equals(String.valueOf(ZOOM))) {
            throw new IllegalArgumentException("Not a zoom-" + ZOOM + " tile id: " + id);
        }
        return new Tile(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
    }

    public double west() {
        return lon(x);
    }

    public double east() {
        return lon(x + 1);
    }

    public double north() {
        return lat(y);
    }

    public double south() {
        return lat(y + 1);
    }

    private static double lon(int x) {
        return (double) x / SIZE * 360 - 180;
    }

    private static double lat(int y) {
        return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2.0 * y / SIZE))));
    }
}
