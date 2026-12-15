package io.github.vshageethpratheep06.trucketa.travel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assertions.withinPercentage;

import org.junit.jupiter.api.Test;

class PaceHistogramTest {

    @Test
    void theMeanPaceIsTotalTimeOverTotalDistanceSoTravelTimesAddUp() {
        PaceHistogram histogram = new PaceHistogram();
        histogram.add(60, 1000); // 1 km at 60 s/km
        histogram.add(300, 500); // 500 m at 600 s/km

        // 360 s over 1.5 km, not the average of the two paces, (60 + 600) / 2.
        assertThat(histogram.meanSecondsPerKm()).isCloseTo(240, within(1e-9));
        assertThat(histogram.count()).isEqualTo(2);
    }

    @Test
    void quantilesAreReadFromTheBinsToWithinAPercent() {
        PaceHistogram histogram = new PaceHistogram();
        for (int secondsPerKm = 100; secondsPerKm < 1100; secondsPerKm++) {
            histogram.add(secondsPerKm, 1000);
        }

        assertThat(histogram.quantile(0.1)).isCloseTo(200, withinPercentage(1));
        assertThat(histogram.quantile(0.5)).isCloseTo(600, withinPercentage(1));
        assertThat(histogram.quantile(0.9)).isCloseTo(1000, withinPercentage(1));
    }

    @Test
    void theHistogramsOfTwoDaysAddUpToTheHistogramOfAllTheirTraversals() {
        PaceHistogram monday = new PaceHistogram();
        PaceHistogram tuesday = new PaceHistogram();
        PaceHistogram both = new PaceHistogram();
        for (int i = 0; i < 100; i++) {
            double seconds = 50 + i * 7;
            double metres = 200 + i * 3;
            (i % 2 == 0 ? monday : tuesday).add(seconds, metres);
            both.add(seconds, metres);
        }

        monday.addAll(tuesday);

        assertThat(monday).isEqualTo(both);
        assertThat(monday.quantile(0.9)).isEqualTo(both.quantile(0.9));
    }

    @Test
    void aHistogramStoredAsItsBinsAndTotalsReadsBackTheSame() {
        PaceHistogram histogram = new PaceHistogram();
        histogram.add(70, 600);
        histogram.add(45, 580);

        PaceHistogram stored = PaceHistogram.of(histogram.bins(), histogram.count(), histogram.seconds(),
                histogram.metres());

        assertThat(stored).isEqualTo(histogram);
        assertThatIllegalArgumentException().isThrownBy(() -> PaceHistogram.of(new int[10], 0, 0, 0));
    }

    @Test
    void pacesBeyondTheRangeAreCountedInTheEndBins() {
        PaceHistogram histogram = new PaceHistogram();
        histogram.add(1, 1000);
        histogram.add(10_000, 1000);

        assertThat(histogram.bins()[0]).isEqualTo(1);
        assertThat(histogram.bins()[PaceHistogram.BINS - 1]).isEqualTo(1);
    }
}
