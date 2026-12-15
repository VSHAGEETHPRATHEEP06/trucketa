package io.github.vshageethpratheep06.trucketa.travel;

/**
 * How fast trucks cross a tile in one hour bucket, in seconds per kilometre.
 *
 * @param meanSecondsPerKm total time over total distance: the one to add up for an ETA
 * @param p10SecondsPerKm  a fast crossing: 10% were faster
 * @param p50SecondsPerKm  the median crossing
 * @param p90SecondsPerKm  a slow crossing: 10% were slower
 * @param samples          traversals behind it
 * @param source           where it comes from
 */
public record Pace(double meanSecondsPerKm, double p10SecondsPerKm, double p50SecondsPerKm, double p90SecondsPerKm,
                   long samples, Source source) {

    public enum Source {
        /** The tile in this hour bucket. */
        TILE,
        /** The tile over all hours, scaled by how much slower or faster the whole city is in this hour bucket. */
        TILE_SCALED,
        /** The whole city in this hour bucket, for a tile with too little history of its own. */
        CITY
    }

    /** The pace of the traversals in a histogram that has at least one. */
    public static Pace of(PaceHistogram histogram, Source source) {
        return new Pace(histogram.meanSecondsPerKm(), histogram.quantile(0.1), histogram.quantile(0.5),
                histogram.quantile(0.9), histogram.count(), source);
    }

    Pace scaled(double factor, Source source) {
        return new Pace(meanSecondsPerKm * factor, p10SecondsPerKm * factor, p50SecondsPerKm * factor,
                p90SecondsPerKm * factor, samples, source);
    }

    /** Expected seconds to cover {@code metres} at this pace. */
    public double seconds(double metres) {
        return metres / 1000 * meanSecondsPerKm;
    }
}
