package io.github.vshageethpratheep06.trucketa.simulator.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class SimulatedTruckTest {

    private static final Instant T0 = Instant.parse("2026-12-11T08:00:00Z");
    private static final GeoPoint DEPOT = new GeoPoint(6.9271, 79.8612);
    private static final GeoPoint STOP = DEPOT.offsetMetres(1000, 0); // 1 km north

    private final SimulatedTruck truck = new SimulatedTruck("R-1", "T-1",
            SimulatedRoute.direct(DEPOT, List.of(STOP), Duration.ofSeconds(60)), 10.0);

    @Test
    void drivesTowardsTheFirstStopAtItsSpeed() {
        SimulatedTruck.State state = truck.advance(T0.plusSeconds(10), Duration.ofSeconds(10));

        assertThat(DEPOT.distanceTo(state.position())).isCloseTo(100.0, within(0.5));
        assertThat(state.speedMps()).isEqualTo(10.0);
        assertThat(state.headingDeg()).isCloseTo(0.0, within(0.01));
        assertThat(state.atStop()).isEqualTo(-1);
    }

    @Test
    void inTrafficItDrivesSlowerAndReportsTheSpeedItReallyDrives() {
        Instant rushHour = Instant.parse("2026-12-11T02:30:00Z"); // 08:00 in Colombo, a Friday
        var inTraffic = new SimulatedTruck("R-1", "T-1", SimulatedRoute.direct(DEPOT, List.of(STOP),
                Duration.ofSeconds(60)), 10.0, Traffic.city(DEPOT, java.time.ZoneId.of("Asia/Colombo")));

        SimulatedTruck.State state = inTraffic.advance(rushHour.plusSeconds(10), Duration.ofSeconds(10));

        assertThat(state.speedMps()).isCloseTo(4.0, within(1e-9)); // 60% slower at the centre in a rush hour
        assertThat(DEPOT.distanceTo(state.position())).isCloseTo(40.0, within(0.5));
    }

    @Test
    void stopsAtTheStopForTheDwellTimeThenLeaves() {
        SimulatedTruck.State arrived = truck.advance(T0.plusSeconds(101), Duration.ofSeconds(101));
        SimulatedTruck.State dwelling = truck.advance(T0.plusSeconds(150), Duration.ofSeconds(50));
        SimulatedTruck.State leaving = truck.advance(T0.plusSeconds(170), Duration.ofSeconds(20));

        assertThat(arrived.position()).isEqualTo(STOP);
        assertThat(arrived.speedMps()).isZero();
        assertThat(arrived.atStop()).isZero();
        assertThat(dwelling.position()).isEqualTo(STOP);
        assertThat(dwelling.atStop()).isZero();
        assertThat(leaving.speedMps()).isEqualTo(10.0);
        assertThat(leaving.atStop()).isEqualTo(-1);
        assertThat(STOP.distanceTo(leaving.position())).isCloseTo(200.0, within(0.5)); // back towards the depot
    }

    @Test
    void finishesWhenItIsBackAtTheDepotAndKeepsItsVisitsAsGroundTruth() {
        truck.advance(T0.plusSeconds(101), Duration.ofSeconds(101));  // at the stop
        truck.advance(T0.plusSeconds(170), Duration.ofSeconds(69));   // dwelt 60 s, leaves
        SimulatedTruck.State home = truck.advance(T0.plusSeconds(300), Duration.ofSeconds(130));

        assertThat(truck.isFinished()).isTrue();
        assertThat(home.position()).isEqualTo(DEPOT);
        assertThat(home.speedMps()).isZero();
        assertThat(truck.visits()).containsExactly(
                new SimulatedTruck.Visit(0, T0.plusSeconds(101), T0.plusSeconds(170)));
    }

    @Test
    void waitsAtARedLightOnTheWay() {
        var route = new SimulatedRoute(DEPOT, List.of(STOP), Duration.ofSeconds(60), List.of(
                new SimulatedRoute.Leg(DEPOT, STOP, List.of(new SimulatedRoute.Hold(300, Duration.ofSeconds(40))),
                        0, Duration.ofSeconds(60)),
                new SimulatedRoute.Leg(STOP, DEPOT, List.of(), -1, Duration.ZERO)));
        var truck = new SimulatedTruck("R-1", "T-1", route, 10.0);

        SimulatedTruck.State atTheLight = truck.advance(T0.plusSeconds(31), Duration.ofSeconds(31));
        SimulatedTruck.State stillWaiting = truck.advance(T0.plusSeconds(60), Duration.ofSeconds(29));
        SimulatedTruck.State goingAgain = truck.advance(T0.plusSeconds(72), Duration.ofSeconds(12));

        assertThat(DEPOT.distanceTo(atTheLight.position())).isCloseTo(300.0, within(0.5));
        assertThat(atTheLight.speedMps()).isZero();
        assertThat(atTheLight.atStop()).as("a red light is not a stop").isEqualTo(-1);
        assertThat(DEPOT.distanceTo(stillWaiting.position())).isCloseTo(300.0, within(0.5));
        assertThat(goingAgain.speedMps()).isEqualTo(10.0);
        assertThat(DEPOT.distanceTo(goingAgain.position())).isCloseTo(420.0, within(0.5));
    }
}
