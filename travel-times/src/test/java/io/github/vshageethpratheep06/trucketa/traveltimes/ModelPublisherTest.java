package io.github.vshageethpratheep06.trucketa.traveltimes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.HourPace;
import io.github.vshageethpratheep06.trucketa.contracts.PaceSource;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.contracts.WindowBin;
import io.github.vshageethpratheep06.trucketa.contracts.WindowCalibration;
import io.github.vshageethpratheep06.trucketa.travel.DwellTotals;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.HourBucket;
import io.github.vshageethpratheep06.trucketa.travel.PaceHistogram;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;

class ModelPublisherTest {

    private static final int EIGHT_AM = 8; // the weekday hour bucket

    @Test
    void aBuildIsEveryTileWithHistoryOfItsOwnInIdOrderThenTheCity() {
        Map<Tile, PaceHistogram[]> histograms = new HashMap<>();
        traversals(histograms, new Tile(47306, 31503), 30, 100);
        traversals(histograms, new Tile(47306, 31502), 30, 200);
        traversals(histograms, new Tile(47307, 31503), 3, 150); // too few for a pace of its own
        TravelTimeModel model = TravelTimeModel.build(histograms, ZoneId.of("Asia/Colombo"), "v-1", 20);
        Instant builtAt = Instant.parse("2026-12-12T22:30:00Z");

        List<SegmentTravelTimes> records = ModelPublisher.records(model, builtAt);

        assertThat(records).extracting(SegmentTravelTimes::getSegmentId)
                .containsExactly("16/47306/31502", "16/47306/31503", ModelPublisher.CITY);
        assertThat(records).allSatisfy(record -> {
            assertThat(record.getModelVersion()).isEqualTo("v-1");
            assertThat(record.getZone()).isEqualTo("Asia/Colombo");
            assertThat(record.getBuiltAt()).isEqualTo(builtAt);
            assertThat(record.getHours()).hasSize(HourBucket.COUNT);
        });
        HourPace depotAtEight = records.get(1).getHours().get(EIGHT_AM);
        assertThat(depotAtEight.getMeanSecondsPerKm()).isCloseTo(100, within(1e-9));
        assertThat(depotAtEight.getSamples()).isEqualTo(30);
        assertThat(depotAtEight.getSource()).isEqualTo(PaceSource.TILE);
        assertThat(records.get(1).getHours().get(EIGHT_AM + 1).getSource()).isEqualTo(PaceSource.TILE_SCALED);
        HourPace cityAtEight = records.getLast().getHours().get(EIGHT_AM);
        assertThat(cityAtEight.getSamples()).isEqualTo(63);
        assertThat(cityAtEight.getMeanSecondsPerKm()).isCloseTo((30 * 100 + 30 * 200 + 3 * 150) / 63.0, within(1e-9));
        assertThat(cityAtEight.getSource()).isEqualTo(PaceSource.CITY);
        assertThat(records).extracting(SegmentTravelTimes::getDwell).as("too few stop visits").containsOnlyNulls();
    }

    @Test
    void theCityRecordSaysHowMuchLongerThanPlannedStopsTookOnceThereAreEnoughVisits() {
        Map<Tile, PaceHistogram[]> histograms = new HashMap<>();
        traversals(histograms, new Tile(47306, 31503), 30, 100);
        DwellTotals visits = new DwellTotals(25, 25 * 150, 25 * 120);
        TravelTimeModel model = TravelTimeModel.build(histograms, visits, ZoneId.of("Asia/Colombo"), "v-2", 20);

        List<SegmentTravelTimes> records = ModelPublisher.records(model, Instant.parse("2026-12-12T22:30:00Z"));

        assertThat(records.getFirst().getDwell()).as("a tile's record").isNull();
        assertThat(records.getLast().getDwell().getVisits()).isEqualTo(25);
        assertThat(records.getLast().getDwell().getRatio()).isCloseTo(1.25, within(1e-9));
    }

    @Test
    void theCityRecordCarriesTheDeliveryWindowsOnceCalibrated() {
        Map<Tile, PaceHistogram[]> histograms = new HashMap<>();
        traversals(histograms, new Tile(47306, 31503), 30, 100);
        TravelTimeModel model = TravelTimeModel.build(histograms, ZoneId.of("Asia/Colombo"), "v-3", 20);
        EtaWindows windows = new EtaWindows(0.9, List.of(new EtaWindows.Bin(0, 5000, -42, 140),
                new EtaWindows.Bin(15, 800, -300, 420)));

        List<SegmentTravelTimes> uncalibrated = ModelPublisher.records(model, Instant.parse("2026-12-12T22:30:00Z"));
        List<SegmentTravelTimes> records = ModelPublisher.records(model.withWindows(windows),
                Instant.parse("2026-12-12T22:30:00Z"));

        assertThat(uncalibrated.getLast().getWindows()).isNull();
        assertThat(records.getFirst().getWindows()).as("a tile's record").isNull();
        assertThat(records.getLast().getWindows()).isEqualTo(new WindowCalibration(0.9, List.of(
                new WindowBin(0, 5000L, -42.0, 140.0), new WindowBin(15, 800L, -300.0, 420.0))));
    }

    /** {@code count} crossings of a kilometre each, at {@code secondsPerKm}, at 08:00 on weekdays. */
    private static void traversals(Map<Tile, PaceHistogram[]> histograms, Tile tile, int count, double secondsPerKm) {
        PaceHistogram[] hours = histograms.computeIfAbsent(tile, t -> DaySummary.hours());
        for (int i = 0; i < count; i++) {
            hours[EIGHT_AM].add(secondsPerKm, 1000);
        }
    }
}
