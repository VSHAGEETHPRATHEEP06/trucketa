package io.github.vshageethpratheep06.trucketa.simulator.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;

class RouteGeneratorTest {

    private static final GeoPoint DEPOT = new GeoPoint(6.9271, 79.8612);
    private static final Duration DWELL = Duration.ofMinutes(2);

    @RepeatedTest(20)
    void aPassByStopLiesBesideTheLegToTheStopBeforeIt(RepetitionInfo run) {
        SimulatedRoute route = generate(only(1.0, 0, 0, 0), 6, run.getCurrentRepetition());

        List<GeoPoint> stops = route.plannedStops();
        for (int s = 1; s < stops.size(); s++) {
            GeoPoint from = s > 1 ? stops.get(s - 2) : DEPOT;
            assertThat(distanceToLeg(from, stops.get(s - 1), stops.get(s))).isBetween(9.5, 50.5);
        }
    }

    @RepeatedTest(20)
    void aRedLightCanWaitRightBesideAStopTheTruckDrivesPast(RepetitionInfo run) {
        SimulatedRoute route = generate(only(1.0, 1.0, 0, 0), 4, run.getCurrentRepetition());

        // Every stop after the first lies beside an earlier leg; the red light is on the nearest leg driven before
        // the delivery (legs double back, so it is not always the leg the stop was placed beside).
        for (int s = 1; s < 4; s++) {
            GeoPoint stop = route.plannedStops().get(s);
            assertThat(route.legs().subList(0, s)).anySatisfy(leg -> assertThat(leg.holds()).anySatisfy(hold ->
                    assertThat(leg.from().moveTowards(leg.to(), hold.atM()).distanceTo(stop)).isLessThan(56.0)));
        }
    }

    @RepeatedTest(20)
    void trucksParkNearTheGeocodeAndStayAboutAsLongAsPlanned(RepetitionInfo run) {
        SimulatedRoute route = generate(only(0, 0, 0, 35), 6, run.getCurrentRepetition());

        for (SimulatedRoute.Leg leg : route.legs()) {
            if (leg.stop() >= 0) {
                assertThat(leg.to().distanceTo(route.plannedStops().get(leg.stop()))).isLessThanOrEqualTo(35.5);
                assertThat(leg.dwell()).isBetween(Duration.ofSeconds(90), Duration.ofSeconds(180));
            }
        }
        assertThat(route.legs().getLast().to()).isEqualTo(DEPOT);
    }

    @Test
    void aDriverSometimesSwapsTwoNeighbouringStops() {
        List<Integer> order = generate(only(0, 0, 1.0, 0), 6, 1).visitOrder();

        List<Integer> moved = IntStream.range(0, order.size()).filter(i -> order.get(i) != i).boxed().toList();
        assertThat(moved).hasSize(2);
        assertThat(moved.get(1) - moved.get(0)).isEqualTo(1);
        assertThat(order).containsExactlyInAnyOrder(0, 1, 2, 3, 4, 5);
    }

    @Test
    void redLightsLieOnTheLegInTheOrderTheTruckMeetsThem() {
        SimulatedRoute route = new RouteGenerator(Conditions.realistic(), new Random(11))
                .generate(DEPOT, 6, 5000, DWELL);

        assertThat(route.legs()).anySatisfy(leg -> assertThat(leg.holds()).isNotEmpty());
        for (SimulatedRoute.Leg leg : route.legs()) {
            assertThat(leg.holds()).isSortedAccordingTo((a, b) -> Double.compare(a.atM(), b.atM()));
            assertThat(leg.holds()).allSatisfy(hold -> {
                assertThat(hold.atM()).isBetween(0.0, leg.lengthM());
                assertThat(hold.duration()).isBetween(Duration.ofSeconds(5), Duration.ofSeconds(90));
            });
        }
    }

    private static SimulatedRoute generate(Conditions conditions, int stops, long seed) {
        return new RouteGenerator(conditions, new Random(seed)).generate(DEPOT, stops, 3000, DWELL);
    }

    private static double distanceToLeg(GeoPoint from, GeoPoint to, GeoPoint point) {
        return from.moveTowards(to, RouteGenerator.alongM(from, to, point)).distanceTo(point);
    }

    /** No GPS or traffic hazards except the ones a test is about. */
    private static Conditions only(double passBy, double passByRedLight, double swap, double parkingOffsetMaxM) {
        return new Conditions(0, 0, 0, 0, 0, parkingOffsetMaxM, 0.75, 1.5, 0, Duration.ZERO, 0,
                passBy, 10, 50, passByRedLight, Duration.ofSeconds(90), swap, 0, Duration.ZERO, 0, 0);
    }
}
