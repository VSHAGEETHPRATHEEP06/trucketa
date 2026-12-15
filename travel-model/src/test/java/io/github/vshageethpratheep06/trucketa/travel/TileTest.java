package io.github.vshageethpratheep06.trucketa.travel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class TileTest {

    private static final double DEPOT_LAT = 6.9271;
    private static final double DEPOT_LON = 79.8612;

    @Test
    void theDepotIsInTheTileAnyWebMapNumbersTheSame() {
        Tile depot = Tile.of(DEPOT_LAT, DEPOT_LON);

        assertThat(depot).isEqualTo(new Tile(47306, 31503));
        assertThat(depot.id()).isEqualTo("16/47306/31503");
    }

    @Test
    void aTileContainsThePointsItWasFoundFromAndIsAbout600MetresAcrossInColombo() {
        Tile depot = Tile.of(DEPOT_LAT, DEPOT_LON);

        assertThat(DEPOT_LAT).isBetween(depot.south(), depot.north());
        assertThat(DEPOT_LON).isBetween(depot.west(), depot.east());
        assertThat(TrackPoint.distanceM(depot.north(), depot.west(), depot.south(), depot.west()))
                .isCloseTo(606, within(1.0));
        assertThat(TrackPoint.distanceM(depot.north(), depot.west(), depot.north(), depot.east()))
                .isCloseTo(606, within(1.0));
    }

    @Test
    void tilesNumberEastwardsAndSouthwards() {
        Tile depot = Tile.of(DEPOT_LAT, DEPOT_LON);

        assertThat(Tile.of(DEPOT_LAT, depot.east() + 1e-6)).isEqualTo(new Tile(depot.x() + 1, depot.y()));
        assertThat(Tile.of(depot.south() - 1e-6, DEPOT_LON)).isEqualTo(new Tile(depot.x(), depot.y() + 1));
    }

    @Test
    void anIdReadsBackAsTheSameTile() {
        Tile depot = Tile.of(DEPOT_LAT, DEPOT_LON);

        assertThat(Tile.parse(depot.id())).isEqualTo(depot);
        assertThatIllegalArgumentException().isThrownBy(() -> Tile.parse("15/47306/31503"));
        assertThatIllegalArgumentException().isThrownBy(() -> Tile.parse("city"));
        assertThatIllegalArgumentException().isThrownBy(() -> new Tile(1 << 16, 0));
    }
}
