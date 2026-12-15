package io.github.vshageethpratheep06.trucketa.tracking.domain;

import static io.github.vshageethpratheep06.trucketa.tracking.FixedTravelTimes.everywhere;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.tracking.FixedTravelTimes;
import io.github.vshageethpratheep06.trucketa.tracking.Plans;
import io.github.vshageethpratheep06.trucketa.travel.Tile;

class HistoryEtaTest {

    private final RouteGeometry square = RouteGeometry.of(Plans.square()); // legs 1000, 1000, 1414 m; 120 s dwells
    /** Where the first leg leaves the depot's tile, to within the 20 m the path is sampled at. */
    private final double depotTileEnds = square.tileStretches().getFirst().toM();
    /** Friday 2026-12-11, 08:00 in Colombo. */
    private static final Instant FRIDAY_8AM = Instant.parse("2026-12-11T02:30:00Z");

    @Test
    void atOnePaceEverywhereAnEtaIsTheDistanceAtThatPacePlusTheDwellsOnTheWay() {
        List<Instant> etas = HistoryEta.etas(square, 0, FRIDAY_8AM, 0, everywhere(100), 1);

        assertThat(etas).containsExactly(FRIDAY_8AM.plusSeconds(100), FRIDAY_8AM.plusSeconds(100 + 120 + 100));
    }

    @Test
    void eachTileTakesItsOwnPace() {
        Tile depot = Tile.of(Plans.DEPOT_LAT, Plans.DEPOT_LON);
        FixedTravelTimes slowAroundTheDepot = new FixedTravelTimes("test", (tile, bucket) -> tile.equals(depot)
                ? 300.0 : 100.0);

        double seconds = HistoryEta.seconds(square, 0, 1000, FRIDAY_8AM, slowAroundTheDepot, 1);

        assertThat(depotTileEnds).isCloseTo(531, within(20.0));
        assertThat(seconds).isCloseTo(depotTileEnds * 0.3 + (1000 - depotTileEnds) * 0.1, within(1e-6));
    }

    @Test
    void eachTileTakesThePaceOfTheHourTheTruckGetsThere() {
        FixedTravelTimes slowerFromNine = new FixedTravelTimes("test", (tile, bucket) -> bucket < 9 ? 100.0 : 200.0);
        Instant justBeforeNine = Instant.parse("2026-12-11T03:29:30Z"); // 08:59:30 in Colombo

        double seconds = HistoryEta.seconds(square, 0, 1000, justBeforeNine, slowerFromNine, 1);

        // Out of the depot's tile 54 s later, at 09:00:24: the rest of the leg at the pace after nine.
        assertThat(seconds).isCloseTo(depotTileEnds * 0.1 + (1000 - depotTileEnds) * 0.2, within(1e-6));
    }

    @Test
    void aTruckSlowerThanTheHistoryGetsEtasLaterInProportionButNotItsDwells() {
        List<Instant> etas = HistoryEta.etas(square, 0, FRIDAY_8AM, 0, everywhere(100), 1.5);

        assertThat(etas).containsExactly(FRIDAY_8AM.plusSeconds(150), FRIDAY_8AM.plusSeconds(150 + 120 + 150));
    }

    @Test
    void aStopReachedHasNoEtaAndItsDwellNoLongerDelaysTheNext() {
        List<Instant> etas = HistoryEta.etas(square, 990, FRIDAY_8AM, 0, everywhere(100), 1);

        assertThat(etas.get(0)).isNull();
        assertThat(etas.get(1)).isEqualTo(FRIDAY_8AM.plusSeconds(101)); // 1010 m at 100 s/km
    }

    @Test
    void eachStopOnTheWayTakesItsPlannedDwellTimesHowMuchLongerStopsReallyTake() {
        List<Instant> etas = HistoryEta.etas(square, 0, FRIDAY_8AM, 0, everywhere(100).withDwellFactor(1.25), 1);

        assertThat(etas).containsExactly(FRIDAY_8AM.plusSeconds(100), FRIDAY_8AM.plusSeconds(100 + 150 + 100));
    }

    @Test
    void aTruckThatMustFinishADwellFirstSetsOffThatMuchLater() {
        List<Instant> etas = HistoryEta.etas(square, 990, FRIDAY_8AM, 30, everywhere(100), 1);

        assertThat(etas.get(1)).isEqualTo(FRIDAY_8AM.plusSeconds(30 + 101));
    }

    @Test
    void thePaceFactorStartsAtOneAndMovesTowardsTheTrucksOwnPace() {
        assertThat(HistoryEta.paceFactor(0, 0, 600)).isEqualTo(1);
        assertThat(HistoryEta.paceFactor(1800, 1200, 600)).isCloseTo(2400.0 / 1800, within(1e-9));
        assertThat(HistoryEta.paceFactor(100_000, 1_000, 600)).isEqualTo(HistoryEta.MAX_FACTOR);
        assertThat(HistoryEta.paceFactor(0, 100_000, 600)).isEqualTo(HistoryEta.MIN_FACTOR);
    }
}
