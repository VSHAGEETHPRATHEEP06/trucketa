package io.github.vshageethpratheep06.trucketa.simulator.domain;

/** Seeds for the {@link java.util.Random} of each simulated trip or truck. */
public final class Seeds {

    private Seeds() {
    }

    /**
     * Spreads a seed over all 64 bits (SplitMix64's finaliser). {@link java.util.Random} seeded with consecutive
     * numbers, as trips and trucks are, makes nearly the same first draw: every trip's first stop would be the same
     * distance from the depot.
     */
    public static long scramble(long seed) {
        long z = (seed ^ (seed >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
