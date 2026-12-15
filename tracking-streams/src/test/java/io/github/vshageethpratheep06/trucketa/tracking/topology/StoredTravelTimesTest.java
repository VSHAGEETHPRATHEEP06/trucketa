package io.github.vshageethpratheep06.trucketa.tracking.topology;

import static io.github.vshageethpratheep06.trucketa.tracking.Segments.CITY;
import static io.github.vshageethpratheep06.trucketa.tracking.Segments.uniform;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.contracts.StopDwell;
import io.github.vshageethpratheep06.trucketa.contracts.WindowBin;
import io.github.vshageethpratheep06.trucketa.contracts.WindowCalibration;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimes;

class StoredTravelTimesTest {

    private static final Tile TILE = new Tile(47306, 31503);
    private static final Tile OTHER = new Tile(47307, 31503);

    private final Map<String, SegmentTravelTimes> store = new HashMap<>();
    private final StoredTravelTimes travelTimes = new StoredTravelTimes(store::get);

    @Test
    void untilACityRecordIsPublishedThereAreNoTravelTimes() {
        store.put(TILE.id(), uniform(TILE.id(), "v1", 100));

        assertThat(travelTimes.current()).isNull();
    }

    @Test
    void aTileOfTheCitysBuildHasItsOwnPaceAndATileWithoutARecordTheCitys() {
        store.put(TILE.id(), uniform(TILE.id(), "v1", 100));
        store.put(CITY, uniform(CITY, "v1", 200));

        TravelTimes current = travelTimes.current();

        assertThat(current.version()).isEqualTo("v1");
        assertThat(current.zone()).isEqualTo(ZoneId.of("Asia/Colombo"));
        assertThat(current.pace(TILE, 8).meanSecondsPerKm()).isEqualTo(100);
        assertThat(current.pace(OTHER, 8).meanSecondsPerKm()).isEqualTo(200);
    }

    @Test
    void aTileLeftOverFromAnEarlierBuildGetsTheCitysPace() {
        store.put(TILE.id(), uniform(TILE.id(), "v1", 100));
        store.put(CITY, uniform(CITY, "v2", 200));

        assertThat(travelTimes.current().pace(TILE, 8).meanSecondsPerKm()).isEqualTo(200);
    }

    @Test
    void pacesAreCachedUntilTheCityRecordNamesANewBuild() {
        store.put(TILE.id(), uniform(TILE.id(), "v1", 100));
        store.put(CITY, uniform(CITY, "v1", 200));
        assertThat(travelTimes.current().pace(TILE, 8).meanSecondsPerKm()).isEqualTo(100);

        store.put(TILE.id(), uniform(TILE.id(), "v2", 120)); // the next build, half written
        assertThat(travelTimes.current().pace(TILE, 8).meanSecondsPerKm()).isEqualTo(100);

        store.put(CITY, uniform(CITY, "v2", 200));
        assertThat(travelTimes.current().pace(TILE, 8).meanSecondsPerKm()).isEqualTo(120);
    }

    @Test
    void theCityRecordSaysHowMuchLongerThanPlannedStopsTake() {
        SegmentTravelTimes city = uniform(CITY, "v1", 200);
        city.setDwell(new StopDwell(5000L, 1.16));
        store.put(CITY, city);
        assertThat(travelTimes.current().dwellFactor()).isEqualTo(1.16);

        store.put(CITY, uniform(CITY, "v2", 200));
        assertThat(travelTimes.current().dwellFactor()).as("no dwell in the build: as planned").isEqualTo(1);

        SegmentTravelTimes broken = uniform(CITY, "v3", 200);
        broken.setDwell(new StopDwell(5000L, 0.0));
        store.put(CITY, broken);
        assertThat(travelTimes.current().dwellFactor()).as("ignored").isEqualTo(1);
    }

    @Test
    void theCityRecordCarriesTheCalibrationOfDeliveryWindows() {
        SegmentTravelTimes city = uniform(CITY, "v1", 200);
        city.setWindows(new WindowCalibration(0.9, List.of(new WindowBin(0, 4000L, -90.0, 120.0),
                new WindowBin(15, 2500L, -240.0, 480.0))));
        store.put(CITY, city);
        assertThat(travelTimes.current().windows()).isEqualTo(new EtaWindows(0.9, List.of(
                new EtaWindows.Bin(0, 4000, -90, 120), new EtaWindows.Bin(15, 2500, -240, 480))));

        store.put(CITY, uniform(CITY, "v2", 200));
        assertThat(travelTimes.current().windows()).as("none in the build").isNull();

        SegmentTravelTimes broken = uniform(CITY, "v3", 200);
        broken.setWindows(new WindowCalibration(0.9, List.of(new WindowBin(5, 4000L, -90.0, 120.0))));
        store.put(CITY, broken);
        assertThat(travelTimes.current().windows()).as("ignored: the first bin must start at 0").isNull();
        assertThat(travelTimes.current().version()).as("the paces are still used").isEqualTo("v3");
    }

    @Test
    void aRecordThatCannotBeUsedIsIgnored() {
        SegmentTravelTimes halfADay = uniform(CITY, "v1", 200);
        halfADay.setHours(halfADay.getHours().subList(0, 24));
        store.put(CITY, halfADay);
        assertThat(travelTimes.current()).isNull();

        SegmentTravelTimes noPace = uniform(TILE.id(), "v2", 100);
        noPace.getHours().get(3).setMeanSecondsPerKm(0.0);
        store.put(TILE.id(), noPace);
        store.put(CITY, uniform(CITY, "v2", 200));
        assertThat(travelTimes.current().pace(TILE, 8).meanSecondsPerKm()).isEqualTo(200);
    }
}
