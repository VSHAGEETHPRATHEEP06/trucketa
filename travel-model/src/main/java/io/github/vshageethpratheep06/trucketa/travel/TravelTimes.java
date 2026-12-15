package io.github.vshageethpratheep06.trucketa.travel;

import java.time.ZoneId;

/** Travel-time history, as an ETA reads it. */
public interface TravelTimes {

    /** The pace in this tile in this {@link HourBucket}: the city's, if the tile has no history of its own. */
    Pace pace(Tile tile, int bucket);

    /** The time zone of the hour buckets. */
    ZoneId zone();

    /** Which build of the model this is. */
    String version();

    /**
     * How much longer than planned trucks really stay at stops: an ETA multiplies each planned dwell by it. 1 when
     * there is too little history to say.
     */
    default double dwellFactor() {
        return 1;
    }

    /** Delivery windows around history ETAs (ADR 0017); null until past ETAs have been scored to calibrate them. */
    default EtaWindows windows() {
        return null;
    }
}
