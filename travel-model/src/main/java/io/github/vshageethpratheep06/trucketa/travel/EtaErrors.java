package io.github.vshageethpratheep06.trucketa.travel;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * How far past ETAs missed, grouped by how far ahead each one put its stop: what {@link EtaWindows} are calibrated on
 * (ADR 0017). An error is the actual minus the predicted arrival, in whole seconds: above zero, the truck got there
 * later than the ETA said.
 *
 * <p>{@link #windows} is split conformal prediction, one horizon bin at a time. Sort a bin's n errors; for coverage c,
 * its window runs from the ⌊(n+1)(1−c)/2⌋-th error to the ⌈(n+1)(1+c)/2⌉-th. If future ETAs miss the way these did
 * (if they are exchangeable with them), a window holds the arrival at least c of the time in each bin, with at most
 * (1−c)/2 of arrivals before it and at most (1−c)/2 after it. Nothing is assumed about how the errors are
 * distributed.
 */
public final class EtaErrors {

    /** Where the horizon bins start, in minutes ahead. */
    public static final int[] HORIZON_MINUTES = {0, 5, 10, 15, 20, 25, 30, 40, 50, 60, 90};

    private final int[] fromMinutes;
    private final List<TreeMap<Long, Long>> counts = new ArrayList<>();

    /** Errors in the standard horizon bins, {@link #HORIZON_MINUTES}. */
    public EtaErrors() {
        this(HORIZON_MINUTES);
    }

    /** @param fromMinutes where each bin starts, in minutes ahead: from 0, ascending */
    public EtaErrors(int... fromMinutes) {
        if (fromMinutes.length == 0 || fromMinutes[0] != 0) {
            throw new IllegalArgumentException("The first bin must start at 0 minutes");
        }
        for (int i = 1; i < fromMinutes.length; i++) {
            if (fromMinutes[i] <= fromMinutes[i - 1]) {
                throw new IllegalArgumentException("Bins must start in ascending order");
            }
        }
        this.fromMinutes = fromMinutes.clone();
        for (int i = 0; i < fromMinutes.length; i++) {
            counts.add(new TreeMap<>());
        }
    }

    public int bins() {
        return fromMinutes.length;
    }

    public int fromMinutes(int bin) {
        return fromMinutes[bin];
    }

    /** The bin of an ETA that put its stop this many seconds ahead. */
    public int bin(double horizonSeconds) {
        int found = 0;
        for (int i = 1; i < fromMinutes.length && fromMinutes[i] * 60.0 <= horizonSeconds; i++) {
            found = i;
        }
        return found;
    }

    /** One ETA that put its stop {@code horizonSeconds} ahead, and missed by {@code errorSeconds}. */
    public void add(double horizonSeconds, double errorSeconds) {
        add(bin(horizonSeconds), Math.round(errorSeconds), 1);
    }

    /** {@code predictions} ETAs in {@code bin} that each missed by {@code errorSeconds}. */
    public void add(int bin, long errorSeconds, long predictions) {
        if (predictions < 0) {
            throw new IllegalArgumentException("A count of predictions cannot be negative: " + predictions);
        }
        if (predictions > 0) {
            counts.get(bin).merge(errorSeconds, predictions, Long::sum);
        }
    }

    public long predictions(int bin) {
        return counts.get(bin).values().stream().mapToLong(Long::longValue).sum();
    }

    public long predictions() {
        long total = 0;
        for (int bin = 0; bin < bins(); bin++) {
            total += predictions(bin);
        }
        return total;
    }

    /**
     * Windows that hold {@code coverage} of arrivals. A bin with fewer than {@code minPredictions} errors is pooled
     * with the bins after it until there are enough; bins at the far end that never get enough are pooled with the
     * last group that did.
     *
     * @return null if there are fewer than {@code minPredictions} errors in all
     * @throws IllegalArgumentException if {@code minPredictions} is too few for a window of that coverage at all
     */
    public EtaWindows windows(double coverage, long minPredictions) {
        if (!(coverage > 0 && coverage < 1)) {
            throw new IllegalArgumentException("Coverage must be between 0 and 1, not " + coverage);
        }
        if (minPredictions < fewestPredictions(coverage)) {
            throw new IllegalArgumentException("%d predictions are too few for a %s window"
                    .formatted(minPredictions, coverage));
        }
        List<int[]> groups = new ArrayList<>(); // first and last bin of each
        int first = 0;
        long n = 0;
        for (int bin = 0; bin < bins(); bin++) {
            n += predictions(bin);
            if (n >= minPredictions) {
                groups.add(new int[] {first, bin});
                first = bin + 1;
                n = 0;
            }
        }
        if (groups.isEmpty()) {
            return null;
        }
        groups.getLast()[1] = bins() - 1;

        List<EtaWindows.Bin> windows = new ArrayList<>();
        for (int[] group : groups) {
            TreeMap<Long, Long> pooled = new TreeMap<>();
            for (int bin = group[0]; bin <= group[1]; bin++) {
                counts.get(bin).forEach((error, count) -> pooled.merge(error, count, Long::sum));
            }
            long size = pooled.values().stream().mapToLong(Long::longValue).sum();
            windows.add(new EtaWindows.Bin(fromMinutes[group[0]], size, nth(pooled, lowerRank(size, coverage)),
                    nth(pooled, upperRank(size, coverage))));
        }
        return new EtaWindows(coverage, windows);
    }

    /** The fewest errors a window of this coverage can be calibrated on: 19 for 0.9. */
    public static long fewestPredictions(double coverage) {
        long n = 1;
        while (lowerRank(n, coverage) < 1 || upperRank(n, coverage) > n) {
            n++;
        }
        return n;
    }

    /** Of n errors sorted, the one a window starts at, counting from 1. The 1e-9 keeps 0.05 × 20 at 1. */
    static long lowerRank(long n, double coverage) {
        return (long) Math.floor((n + 1) * (1 - coverage) / 2 + 1e-9);
    }

    /** Of n errors sorted, the one a window ends at, counting from 1. */
    static long upperRank(long n, double coverage) {
        return (long) Math.ceil((n + 1) * (1 + coverage) / 2 - 1e-9);
    }

    private static long nth(TreeMap<Long, Long> counts, long rank) {
        long seen = 0;
        for (Map.Entry<Long, Long> entry : counts.entrySet()) {
            seen += entry.getValue();
            if (seen >= rank) {
                return entry.getKey();
            }
        }
        throw new IllegalStateException("No error ranked " + rank + " of " + seen);
    }
}
