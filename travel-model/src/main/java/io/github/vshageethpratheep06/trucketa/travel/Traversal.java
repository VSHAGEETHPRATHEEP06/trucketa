package io.github.vshageethpratheep06.trucketa.travel;

/**
 * One crossing of a tile by one truck: how long it took, and how far the truck got across the tile, in a straight
 * line from where it was first seen in the tile to where it was last seen.
 *
 * @param bucket the {@link HourBucket} the crossing started in
 */
public record Traversal(Tile tile, int bucket, double seconds, double metres) {

    public double secondsPerKm() {
        return seconds / (metres / 1000);
    }
}
