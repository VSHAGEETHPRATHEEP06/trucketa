package io.github.vshageethpratheep06.trucketa.travel;

/**
 * Time really spent at stops against the plan: how many visits, their total time at the stops, and their total
 * planned dwell. Totals add up, like pace histograms, so each day is summarised once.
 */
public record DwellTotals(long visits, double actualSeconds, double plannedSeconds) {

    public static final DwellTotals NONE = new DwellTotals(0, 0, 0);

    public DwellTotals {
        if (visits < 0 || actualSeconds < 0 || plannedSeconds < 0) {
            throw new IllegalArgumentException("Dwell totals cannot be negative");
        }
    }

    /** These totals with one more visit. */
    public DwellTotals plus(double actualSeconds, double plannedSeconds) {
        return new DwellTotals(visits + 1, this.actualSeconds + actualSeconds, this.plannedSeconds + plannedSeconds);
    }

    public DwellTotals plus(DwellTotals other) {
        return new DwellTotals(visits + other.visits, actualSeconds + other.actualSeconds,
                plannedSeconds + other.plannedSeconds);
    }

    /** Total time at the stops over their total planned dwell: what an ETA multiplies a planned dwell by. */
    public double ratio() {
        if (plannedSeconds <= 0) {
            throw new IllegalStateException("No planned dwell to compare with");
        }
        return actualSeconds / plannedSeconds;
    }
}
