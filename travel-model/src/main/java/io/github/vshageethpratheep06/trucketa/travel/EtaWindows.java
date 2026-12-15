package io.github.vshageethpratheep06.trucketa.travel;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Delivery windows around history ETAs, calibrated on how far past ETAs missed (ADR 0017). An ETA that puts its stop
 * a given time ahead falls in the bin for that horizon, and its window runs from the ETA plus the bin's
 * {@code startSeconds} to the ETA plus its {@code endSeconds}.
 *
 * @param coverage the share of arrivals a window is meant to hold, such as 0.9
 * @param bins     by horizon, nearest first; the first starts at 0 minutes, and each runs to the next one's start
 */
public record EtaWindows(double coverage, List<Bin> bins) {

    /**
     * @param fromMinutes  for ETAs at least this far ahead, and less far than the next bin's
     * @param predictions  past ETAs behind it
     * @param startSeconds added to an ETA for the start of its window: usually negative
     * @param endSeconds   added to an ETA for the end of its window
     */
    public record Bin(int fromMinutes, long predictions, double startSeconds, double endSeconds) {

        public Bin {
            if (fromMinutes < 0 || predictions < 1 || !Double.isFinite(startSeconds) || !Double.isFinite(endSeconds)
                    || startSeconds > endSeconds) {
                throw new IllegalArgumentException("Not a window bin: from %d min, %d predictions, %s to %s s"
                        .formatted(fromMinutes, predictions, startSeconds, endSeconds));
            }
        }
    }

    /** A window, from its start to its end. */
    public record Window(Instant start, Instant end) {
    }

    public EtaWindows {
        if (!(coverage > 0 && coverage < 1)) {
            throw new IllegalArgumentException("Coverage must be between 0 and 1, not " + coverage);
        }
        bins = List.copyOf(bins);
        if (bins.isEmpty() || bins.getFirst().fromMinutes() != 0) {
            throw new IllegalArgumentException("The first bin must start at 0 minutes: " + bins);
        }
        for (int i = 1; i < bins.size(); i++) {
            if (bins.get(i).fromMinutes() <= bins.get(i - 1).fromMinutes()) {
                throw new IllegalArgumentException("Bins must be nearest first: " + bins);
            }
        }
    }

    /** The bin for an ETA that puts its stop this many seconds ahead. */
    public Bin bin(double horizonSeconds) {
        Bin found = bins.getFirst();
        for (Bin bin : bins) {
            if (bin.fromMinutes() * 60.0 > horizonSeconds) {
                break;
            }
            found = bin;
        }
        return found;
    }

    /**
     * The window around an ETA made at {@code now}. It never starts before {@code now}: the truck cannot get there in
     * the past.
     */
    public Window around(Instant eta, Instant now) {
        Bin bin = bin(Duration.between(now, eta).toMillis() / 1000.0);
        Instant start = max(now, eta.plusMillis(Math.round(bin.startSeconds() * 1000)));
        Instant end = max(start, eta.plusMillis(Math.round(bin.endSeconds() * 1000)));
        return new Window(start, end);
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }
}
