package io.github.vshageethpratheep06.trucketa.travel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.travel.Pace.Source;

class TravelTimeModelTest {

    private static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");
    private static final int NIGHT = 3;
    private static final int RUSH = 8;
    private static final int EVENING = 20;
    private static final Tile BUSY = new Tile(47306, 31503);
    private static final Tile QUIET = new Tile(47306, 31502);
    private static final Tile RARE = new Tile(47306, 31501);
    private static final Tile UNSEEN = new Tile(47306, 31500);
    private static final double CITY_RUSH = (30 * 300 + 5 * 200) / 35.0;
    private static final double CITY_NIGHT = (30 * 100 + 25 * 150) / 55.0;
    private static final double CITY_ALL_HOURS = (30 * 300 + 30 * 100 + 25 * 150 + 5 * 200) / 90.0;

    // Every crossing is 1 km. Busy: 30 at 300 s/km in the rush, 30 at 100 s/km at night. Quiet: 25 at 150 s/km at
    // night. Rare: 5 at 200 s/km in the rush. Nobody drives in the evening.
    private final TravelTimeModel model = TravelTimeModel.build(Map.of(
            BUSY, hours(RUSH, 30, 300, NIGHT, 30, 100),
            QUIET, hours(NIGHT, 25, 150),
            RARE, hours(RUSH, 5, 200)), COLOMBO, "test-1", TravelTimeModel.MIN_SAMPLES);

    @Test
    void aTileCrossedOftenEnoughInAnHourHasItsOwnPaceForThatHour() {
        assertThat(model.pace(BUSY, RUSH)).satisfies(pace -> {
            assertThat(pace.source()).isEqualTo(Source.TILE);
            assertThat(pace.meanSecondsPerKm()).isCloseTo(300, within(1e-9));
            assertThat(pace.p50SecondsPerKm()).isCloseTo(300, within(300 * 0.09));
            assertThat(pace.samples()).isEqualTo(30);
        });
        assertThat(model.pace(QUIET, NIGHT).meanSecondsPerKm()).isCloseTo(150, within(1e-9));
    }

    @Test
    void aTileCrossedTooRarelyInAnHourHasItsUsualPaceMadeAsMuchSlowerAsTheCityIsThen() {
        assertThat(model.pace(QUIET, RUSH)).satisfies(pace -> {
            assertThat(pace.source()).isEqualTo(Source.TILE_SCALED);
            assertThat(pace.meanSecondsPerKm()).isCloseTo(150 * CITY_RUSH / CITY_ALL_HOURS, within(1e-9));
        });
        // Nobody drives in the evening, so the city is as fast then as over all hours.
        assertThat(model.pace(BUSY, EVENING)).satisfies(pace -> {
            assertThat(pace.source()).isEqualTo(Source.TILE_SCALED);
            assertThat(pace.meanSecondsPerKm()).isCloseTo(200, within(1e-9));
        });
    }

    @Test
    void aTileCrossedTooRarelyAltogetherHasTheCitysPace() {
        assertThat(model.tiles()).containsOnlyKeys(BUSY, QUIET);
        assertThat(model.pace(RARE, RUSH)).satisfies(pace -> {
            assertThat(pace.source()).isEqualTo(Source.CITY);
            assertThat(pace.meanSecondsPerKm()).isCloseTo(CITY_RUSH, within(1e-9));
            assertThat(pace.samples()).isEqualTo(35);
        });
        assertThat(model.pace(UNSEEN, NIGHT).meanSecondsPerKm()).isCloseTo(CITY_NIGHT, within(1e-9));
    }

    @Test
    void inAnHourTheCityHasTooFewCrossingsForItHasItsPaceOverAllHours() {
        assertThat(model.pace(UNSEEN, EVENING)).satisfies(pace -> {
            assertThat(pace.source()).isEqualTo(Source.CITY);
            assertThat(pace.meanSecondsPerKm()).isCloseTo(CITY_ALL_HOURS, within(1e-9));
            assertThat(pace.samples()).isEqualTo(90);
        });
        assertThat(model.version()).isEqualTo("test-1");
        assertThat(model.zone()).isEqualTo(COLOMBO);
    }

    @Test
    void stopsTakeTheirPlannedDwellTimesTheRatioOfRealToPlannedOnceEnoughVisitsAreBehindIt() {
        DwellTotals visits = DwellTotals.NONE;
        for (int i = 0; i < 20; i++) { // 120 s planned, 150 s at half the stops and 120 s at the others
            visits = visits.plus(i % 2 == 0 ? 150 : 120, 120);
        }
        DwellTotals tooFew = new DwellTotals(19, 19 * 200, 19 * 120);
        var histograms = Map.of(BUSY, hours(RUSH, 30, 300));

        TravelTimeModel learned = TravelTimeModel.build(histograms, visits, COLOMBO, "dwell", TravelTimeModel.MIN_SAMPLES);
        TravelTimeModel unsure = TravelTimeModel.build(histograms, tooFew, COLOMBO, "few", TravelTimeModel.MIN_SAMPLES);

        assertThat(learned.dwellFactor()).isCloseTo(135.0 / 120, within(1e-9));
        assertThat(learned.hasDwellFactor()).isTrue();
        assertThat(unsure.dwellFactor()).isEqualTo(1);
        assertThat(unsure.hasDwellFactor()).isFalse();
        assertThat(unsure.dwells().visits()).isEqualTo(19);
        assertThat(model.dwellFactor()).as("no visits at all").isEqualTo(1);
    }

    @Test
    void aModelNeedsTraversalsAndAtLeastOneBehindEachPace() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> TravelTimeModel.build(Map.of(), COLOMBO, "empty", TravelTimeModel.MIN_SAMPLES));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> TravelTimeModel.build(Map.of(BUSY, hours(RUSH, 30, 300)), COLOMBO, "zero", 0));
        assertThatIllegalArgumentException().isThrownBy(() -> TravelTimeModel.build(
                Map.of(BUSY, new PaceHistogram[24]), COLOMBO, "day", TravelTimeModel.MIN_SAMPLES));
    }

    /** Histograms of 1 km crossings: bucket, crossings, seconds per km, and again. */
    private static PaceHistogram[] hours(double... bucketCrossingsPace) {
        PaceHistogram[] hours = new PaceHistogram[HourBucket.COUNT];
        Arrays.setAll(hours, b -> new PaceHistogram());
        for (int i = 0; i < bucketCrossingsPace.length; i += 3) {
            for (int n = 0; n < bucketCrossingsPace[i + 1]; n++) {
                hours[(int) bucketCrossingsPace[i]].add(bucketCrossingsPace[i + 2], 1000);
            }
        }
        return hours;
    }
}
