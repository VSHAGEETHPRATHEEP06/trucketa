package io.github.vshageethpratheep06.trucketa.travel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assertions.withinPercentage;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class TraversalsTest {

    private static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");
    private static final double DEPOT_LAT = 6.9271;
    private static final double DEPOT_LON = 79.8612;
    /** Monday 2026-03-09, 07:59:00 in Colombo. */
    private static final Instant START = Instant.parse("2026-03-09T02:29:00Z");
    private static final Tile DEPOT_TILE = Tile.of(DEPOT_LAT, DEPOT_LON);

    @Test
    void eachTileDrivenThroughIsOneTraversalWithTheTimeItTookAndTheHourItStarted() {
        // Leaves at 07:59:30 and drives 2 km north at 10 m/s, a fix every 5 s. The depot is 531 m below the top of
        // its tile; tiles are 606 m tall.
        Track track = depot().stay(30, 5).drive(0, 10, 200, 5).stay(30, 5);

        List<Traversal> traversals = Traversals.of(track.points, List.of(), COLOMBO);

        assertThat(traversals).extracting(Traversal::tile).containsExactly(DEPOT_TILE, north(DEPOT_TILE, 1),
                north(DEPOT_TILE, 2), north(DEPOT_TILE, 3));
        assertThat(traversals).extracting(Traversal::bucket).containsExactly(7, 8, 8, 8);
        assertThat(traversals).allSatisfy(t -> assertThat(t.secondsPerKm()).isCloseTo(100, within(1e-6)));
        assertThat(seconds(traversals)).as("no waiting at either end").isEqualTo(200);
    }

    @Test
    void timeAtAStopIsNotTravel() {
        Track track = depot().stay(30, 5).drive(0, 10, 30, 5).stay(300, 5).drive(0, 10, 20, 5).stay(30, 5);
        TimeRange atStop = new TimeRange(START.plusSeconds(60), START.plusSeconds(360));

        assertThat(Traversals.of(track.points, List.of(), COLOMBO)).singleElement()
                .satisfies(t -> assertThat(t.secondsPerKm()).as("with the delivery").isCloseTo(700, within(1e-6)));
        assertThat(Traversals.of(track.points, List.of(atStop), COLOMBO)).hasSize(2)
                .allSatisfy(t -> assertThat(t.secondsPerKm()).isCloseTo(100, within(1e-6)));
    }

    @Test
    void waitingBeforeLeavingAndAfterArrivingIsNotTravel() {
        Track track = depot().stay(600, 5).drive(0, 10, 100, 5).stay(600, 5);

        List<Traversal> traversals = Traversals.of(track.points, List.of(), COLOMBO);

        assertThat(traversals).hasSize(2)
                .allSatisfy(t -> assertThat(t.secondsPerKm()).isCloseTo(100, within(1e-6)));
        assertThat(seconds(traversals)).isEqualTo(100);
    }

    @Test
    void aSilenceOfMoreThanAMinuteIsNotTravel() {
        Track track = depot().stay(30, 5).drive(0, 10, 20, 5).silence(300).drive(0, 10, 20, 5).stay(30, 5);

        List<Traversal> traversals = Traversals.of(track.points, List.of(), COLOMBO);

        assertThat(traversals).hasSize(2)
                .allSatisfy(t -> assertThat(t.secondsPerKm()).isCloseTo(100, within(1e-6)));
    }

    @Test
    void aFixThrownFarAwayIsDroppedAndTheTraversalGoesOnWithoutIt() {
        Track track = depot().stay(30, 5).drive(0, 10, 40, 5).stay(30, 5);
        int middle = track.points.size() / 2;
        TrackPoint fix = track.points.get(middle);
        TrackPoint jumped = new TrackPoint(fix.time(), fix.lat() + 2000 / Track.METRES_PER_DEGREE, fix.lon());
        track.points.set(middle, jumped);

        assertThat(Traversals.of(track.points, List.of(), COLOMBO)).singleElement().satisfies(t -> {
            assertThat(t.tile()).isEqualTo(DEPOT_TILE);
            assertThat(t.secondsPerKm()).isCloseTo(100, within(1e-6));
        });
    }

    @Test
    void aTileWhoseCornerIsClippedForLessThan100MetresHasNoTraversal() {
        // North-east at 10 m/s, a fix a second, through the north-west corner of the depot's tile: in through its
        // west edge 40 m below the corner, out through its north edge 40 m east of it, 57 m inside.
        double diagonal = 10 / Math.sqrt(2);
        Track track = new Track(DEPOT_TILE.north(), DEPOT_TILE.west(), -300, -340).drive(diagonal, diagonal, 90, 1);

        List<Traversal> traversals = Traversals.of(track.points, List.of(), COLOMBO);

        assertThat(traversals).extracting(Traversal::tile)
                .containsExactly(new Tile(DEPOT_TILE.x() - 1, DEPOT_TILE.y()), north(DEPOT_TILE, 1));
    }

    @Test
    void gpsErrorAndJumpsAsSimulatedDoNotBiasThePace() {
        // 5 km at 10 m/s, a fix a second, a minute's wait at each end; 8 m of error per axis, and one fix in a
        // hundred thrown 40 to 120 m (Conditions.realistic()).
        Random random = new Random(20_261_212L);
        Track track = depot().stay(60, 1).drive(0, 10, 500, 1).stay(60, 1);
        List<TrackPoint> measured = track.points.stream().map(fix -> blur(fix, random)).toList();

        List<Traversal> traversals = Traversals.of(measured, List.of(), COLOMBO);

        double metres = traversals.stream().mapToDouble(Traversal::metres).sum();
        assertThat(seconds(traversals) / (metres / 1000)).isCloseTo(100, withinPercentage(2));
        assertThat(metres).as("most of the drive is measured").isGreaterThan(4500);
    }

    private static TrackPoint blur(TrackPoint fix, Random random) {
        double north = random.nextGaussian() * 8;
        double east = random.nextGaussian() * 8;
        if (random.nextDouble() < 0.01) {
            double jump = 40 + random.nextDouble() * 80;
            double bearing = random.nextDouble() * 2 * Math.PI;
            north += jump * Math.cos(bearing);
            east += jump * Math.sin(bearing);
        }
        return new TrackPoint(fix.time(), fix.lat() + north / Track.METRES_PER_DEGREE,
                fix.lon() + east / (Track.METRES_PER_DEGREE * Math.cos(Math.toRadians(fix.lat()))));
    }

    private static double seconds(List<Traversal> traversals) {
        return traversals.stream().mapToDouble(Traversal::seconds).sum();
    }

    private static Tile north(Tile tile, int tiles) {
        return new Tile(tile.x(), tile.y() - tiles);
    }

    private static Track depot() {
        return new Track(DEPOT_LAT, DEPOT_LON, 0, 0);
    }

    /** A truck's fixes from {@link #START}, in metres east and north of a point on the map. */
    private static final class Track {

        static final double METRES_PER_DEGREE = 6_371_008.8 * Math.PI / 180;

        final double originLat;
        final double originLon;
        final List<TrackPoint> points = new ArrayList<>();
        double east;
        double north;
        Instant time = START;

        Track(double originLat, double originLon, double eastM, double northM) {
            this.originLat = originLat;
            this.originLon = originLon;
            this.east = eastM;
            this.north = northM;
            fix();
        }

        Track drive(double eastMps, double northMps, int seconds, int fixEvery) {
            for (int t = fixEvery; t <= seconds; t += fixEvery) {
                east += eastMps * fixEvery;
                north += northMps * fixEvery;
                time = time.plusSeconds(fixEvery);
                fix();
            }
            return this;
        }

        Track stay(int seconds, int fixEvery) {
            return drive(0, 0, seconds, fixEvery);
        }

        /** Stands still sending nothing. */
        Track silence(int seconds) {
            time = time.plusSeconds(seconds);
            return this;
        }

        private void fix() {
            points.add(new TrackPoint(time, originLat + north / METRES_PER_DEGREE,
                    originLon + east / (METRES_PER_DEGREE * Math.cos(Math.toRadians(originLat)))));
        }
    }
}
