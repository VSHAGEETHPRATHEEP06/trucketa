package io.github.vshageethpratheep06.trucketa.tracking.domain;

import static io.github.vshageethpratheep06.trucketa.tracking.Plans.at;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.tracking.Plans;
import io.github.vshageethpratheep06.trucketa.tracking.domain.RouteGeometry.TileStretch;
import io.github.vshageethpratheep06.trucketa.travel.Tile;

class RouteGeometryTest {

    private final RouteGeometry square = RouteGeometry.of(Plans.square());

    @Test
    void measuresTheLegsInVisitingOrder() {
        assertThat(square.lengthM()).isCloseTo(1000 + 1000 + Math.sqrt(2) * 1000, within(1.0));
        assertThat(square.stopDistanceM(0)).isCloseTo(1000, within(0.5));
        assertThat(square.stopDistanceM(1)).isCloseTo(2000, within(0.5));
    }

    @Test
    void projectsAFixOntoThePath() {
        LatLon fix = at(400, 30); // 400 m up the first leg, 30 m to the side

        RouteGeometry.Match match = square.match(fix.getLat(), fix.getLon(), 0, square.lengthM());

        assertThat(match.distanceAlongM()).isCloseTo(400, within(0.5));
        assertThat(match.offRouteM()).isCloseTo(30, within(0.5));
    }

    @Test
    void theWindowKeepsAFixOnItsOwnLegWhenAnotherLegIsCloser() {
        RouteGeometry crossing = RouteGeometry.of(Plans.crossing());
        LatLon fix = at(1000, 55); // 55 m from the first leg, about 45 m from the return leg

        RouteGeometry.Match anywhere = crossing.match(fix.getLat(), fix.getLon(), 0, crossing.lengthM());
        RouteGeometry.Match windowed = crossing.match(fix.getLat(), fix.getLon(), 850, 1300);

        assertThat(anywhere.distanceAlongM()).isGreaterThan(3000); // the naive answer: nearly home
        assertThat(windowed.distanceAlongM()).isCloseTo(1000, within(0.5));
    }

    @Test
    void whereThePathDoublesBackAFixBelongsToTheWayThereUntilTheTruckIsPastTheTurn() {
        // Depot → S1 (1 km north) → S2 (100 m back south, 30 m east): the leg after S1 runs close to the leg before.
        RouteGeometry hairpin = RouteGeometry.of(Plans.plan("R-H", at(1000, 0), at(900, 30)));
        LatLon approaching = at(950, 20); // 50 m short of S1, thrown 20 m east: 5 m from the leg after S1

        RouteGeometry.Match nearest = hairpin.match(approaching.getLat(), approaching.getLon(), 800, 1300);
        RouteGeometry.Match earliest = hairpin.match(approaching.getLat(), approaching.getLon(), 800, 1300, 25);

        assertThat(nearest.distanceAlongM()).as("past S1 before getting there").isCloseTo(1054, within(1.0));
        assertThat(earliest.distanceAlongM()).isCloseTo(950, within(0.5));
        assertThat(earliest.offRouteM()).isCloseTo(20, within(0.5));

        // Once the truck has been to S1, the window starts 50 m before it, and a fix 80 m down the next leg is
        // more than 25 m from any of that: it goes on the next leg.
        LatLon leaving = at(920, 24);
        RouteGeometry.Match onTheWayBack = hairpin.match(leaving.getLat(), leaving.getLon(), 950, 1300, 25);
        assertThat(onTheWayBack.distanceAlongM()).isCloseTo(1000 + 80 * Math.hypot(1, 0.3), within(0.5));
    }

    @Test
    void nearAStopOrTheDepotIsAStraightLineFromItWhereverThePathGoes() {
        assertThat(square.nearStopOrDepot(at(1000, 50).getLat(), at(1000, 50).getLon(), 60)).as("S1").isTrue();
        assertThat(square.nearStopOrDepot(at(1040, 40).getLat(), at(1040, 40).getLon(), 60)).as("off the path")
                .isTrue();
        assertThat(square.nearStopOrDepot(at(30, -30).getLat(), at(30, -30).getLon(), 60)).as("depot").isTrue();
        assertThat(square.nearStopOrDepot(at(1000, 70).getLat(), at(1000, 70).getLon(), 60)).isFalse();
        assertThat(square.nearStopOrDepot(at(500, 0).getLat(), at(500, 0).getLon(), 60)).as("on the path")
                .isFalse();
    }

    @Test
    void findsTheFirstStopFurtherAlongThatAFixIsCloseTo() {
        LatLon nearS2 = at(1030, 1020);

        assertThat(square.distanceToStopM(1, nearS2.getLat(), nearS2.getLon())).isCloseTo(Math.hypot(30, 20),
                within(0.1));
        RouteGeometry.Match match = square.stopWithin(nearS2.getLat(), nearS2.getLon(), 500, 50);
        assertThat(match.distanceAlongM()).isCloseTo(2000, within(0.5));
        assertThat(match.offRouteM()).isCloseTo(Math.hypot(30, 20), within(0.1));
        assertThat(square.stopWithin(nearS2.getLat(), nearS2.getLon(), 500, 30)).as("too far").isNull();
        assertThat(square.stopWithin(nearS2.getLat(), nearS2.getLon(), 2000, 50)).as("not further along").isNull();
    }

    @Test
    void aFirstFixAtTheDepotIsTheStartOfTheRouteNotTheEnd() {
        LatLon fix = at(3, -2);

        RouteGeometry.Match match = square.matchFirst(fix.getLat(), fix.getLon(), 25);

        assertThat(match.distanceAlongM()).isLessThan(5);
    }

    @Test
    void findsThePointAtADistanceAlongThePath() {
        assertThat(square.pointAt(400)).satisfies(point -> {
            assertThat(point.lat()).isCloseTo(at(400, 0).getLat(), within(1e-7)); // about a centimetre
            assertThat(point.lon()).isCloseTo(at(400, 0).getLon(), within(1e-7));
        });
        assertThat(square.pointAt(1500)).satisfies(point -> {
            assertThat(point.lat()).isCloseTo(at(1000, 500).getLat(), within(1e-7));
            assertThat(point.lon()).isCloseTo(at(1000, 500).getLon(), within(1e-7));
        });
        assertThat(square.pointAt(-10)).isEqualTo(square.pointAt(0));
    }

    @Test
    void cutsThePathIntoTheTilesItRunsThroughInOrder() {
        List<TileStretch> stretches = square.tileStretches();
        Tile depot = Tile.of(Plans.DEPOT_LAT, Plans.DEPOT_LON);

        assertThat(stretches.getFirst().fromM()).isZero();
        assertThat(stretches.getLast().toM()).isEqualTo(square.lengthM());
        for (int i = 1; i < stretches.size(); i++) {
            assertThat(stretches.get(i).fromM()).isEqualTo(stretches.get(i - 1).toM());
            assertThat(stretches.get(i).tile()).isNotEqualTo(stretches.get(i - 1).tile());
        }
        // The first leg runs north: 531 m in the depot's tile, then into the tile above it.
        assertThat(stretches.get(0).tile()).isEqualTo(depot);
        assertThat(stretches.get(0).toM()).isCloseTo(531, within(RouteGeometry.TILE_SAMPLE_M));
        assertThat(stretches.get(1).tile()).isEqualTo(new Tile(depot.x(), depot.y() - 1));
        assertThat(stretches.getLast().tile()).as("home").isEqualTo(depot);
    }
}
