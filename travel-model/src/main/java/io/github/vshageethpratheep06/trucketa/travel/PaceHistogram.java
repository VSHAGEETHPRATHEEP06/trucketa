package io.github.vshageethpratheep06.trucketa.travel;

import java.util.Arrays;

/**
 * The paces of many traversals, in seconds per kilometre: how many fell into each of {@value #BINS} bins spaced
 * evenly on a log scale from 20 s/km (180 km/h) to 3,600 s/km (1 km/h), plus the total time and distance for the
 * mean. Histograms add up, so each day is summarised once and a model sums the days it uses.
 */
public final class PaceHistogram {

    public static final int BINS = 64;
    static final double MIN_SECONDS_PER_KM = 20;
    static final double MAX_SECONDS_PER_KM = 3600;
    private static final double LOG_MIN = Math.log(MIN_SECONDS_PER_KM);
    private static final double LOG_STEP = (Math.log(MAX_SECONDS_PER_KM) - LOG_MIN) / BINS;

    private final int[] bins;
    private long count;
    private double seconds;
    private double metres;

    public PaceHistogram() {
        this(new int[BINS], 0, 0, 0);
    }

    private PaceHistogram(int[] bins, long count, double seconds, double metres) {
        this.bins = bins;
        this.count = count;
        this.seconds = seconds;
        this.metres = metres;
    }

    /** A histogram as stored: bin counts, the number of traversals, their total time and distance. */
    public static PaceHistogram of(int[] bins, long count, double seconds, double metres) {
        if (bins.length != BINS) {
            throw new IllegalArgumentException("A pace histogram has " + BINS + " bins, not " + bins.length);
        }
        return new PaceHistogram(bins.clone(), count, seconds, metres);
    }

    public void add(Traversal traversal) {
        add(traversal.seconds(), traversal.metres());
    }

    public void add(double seconds, double metres) {
        bins[bin(seconds / (metres / 1000))]++;
        count++;
        this.seconds += seconds;
        this.metres += metres;
    }

    public void addAll(PaceHistogram other) {
        for (int i = 0; i < BINS; i++) {
            bins[i] += other.bins[i];
        }
        count += other.count;
        seconds += other.seconds;
        metres += other.metres;
    }

    public long count() {
        return count;
    }

    public double seconds() {
        return seconds;
    }

    public double metres() {
        return metres;
    }

    public int[] bins() {
        return bins.clone();
    }

    /** Total time over total distance: the pace whose travel times add up to the real ones. */
    public double meanSecondsPerKm() {
        return seconds / (metres / 1000);
    }

    /** The pace that a share {@code p} of traversals was faster than, interpolated within its bin. */
    public double quantile(double p) {
        if (count == 0) {
            throw new IllegalStateException("No traversals");
        }
        double rank = p * count;
        long below = 0;
        for (int i = 0; i < BINS; i++) {
            if (bins[i] > 0 && below + bins[i] >= rank) {
                double within = (rank - below) / bins[i];
                return Math.exp(LOG_MIN + (i + within) * LOG_STEP);
            }
            below += bins[i];
        }
        return MAX_SECONDS_PER_KM;
    }

    static int bin(double secondsPerKm) {
        return Math.clamp((int) Math.floor((Math.log(secondsPerKm) - LOG_MIN) / LOG_STEP), 0, BINS - 1);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PaceHistogram other && count == other.count && seconds == other.seconds
                && metres == other.metres && Arrays.equals(bins, other.bins);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bins) * 31 + Long.hashCode(count);
    }
}
