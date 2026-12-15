package io.github.vshageethpratheep06.trucketa.travel;

import java.time.Instant;

/** From {@code from} to {@code to}; an open end is {@link Instant#MAX}. */
public record TimeRange(Instant from, Instant to) {

    public TimeRange {
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("A range cannot end before it starts: " + from + " to " + to);
        }
    }

    /** Whether the time between {@code start} and {@code end} has any part in this range. */
    public boolean overlaps(Instant start, Instant end) {
        return start.isBefore(to) && end.isAfter(from);
    }
}
