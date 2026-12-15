package io.github.vshageethpratheep06.trucketa.tracking.domain;

import static io.github.vshageethpratheep06.trucketa.tracking.FixedTravelTimes.everywhere;
import static io.github.vshageethpratheep06.trucketa.tracking.Pings.T0;
import static io.github.vshageethpratheep06.trucketa.tracking.Plans.position;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.tracking.Plans;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimes;

class ProgressTrackerTest {

    private final RoutePlan square = Plans.square(); // legs 1000 m, 1000 m, 1414 m; 10 m/s; 120 s dwell
    private final RouteGeometry squarePath = RouteGeometry.of(square);
    private final TravelTimes history = everywhere(100); // 10 m/s

    @Test
    void theFirstFixAtTheDepotGivesPlannedEtasForEveryStop() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 0, 0), square);

        assertThat(progress.getDistanceAlongM()).isCloseTo(0, within(0.5));
        assertThat(progress.getStops()).noneMatch(s -> s.getPassed());
        // S1: 1000 m at 10 m/s. S2: 2000 m at 10 m/s plus the 120 s dwell at S1.
        assertThat(progress.getStops().get(0).getEta()).isEqualTo(T0.plusSeconds(100));
        assertThat(progress.getStops().get(1).getEta()).isEqualTo(T0.plusSeconds(320));
        assertThat(progress.getEtaModel()).isEqualTo(ProgressTracker.MODEL);
    }

    @Test
    void progressSaysWhenTheIngestApiReceivedTheFixItComesFrom() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 500, 0), square);

        assertThat(progress.getReceivedTime()).isEqualTo(T0.plusMillis(300));
    }

    @Test
    void gpsNoiseAlongTheRoadNeverMovesTheTruckBackwards() {
        RouteProgress at500 = ProgressTracker.update(null, position("R-1", T0, 500, 0), square);

        RouteProgress next = ProgressTracker.update(at500, position("R-1", T0.plusSeconds(1), 480, 3), square);

        assertThat(next.getDistanceAlongM()).isCloseTo(500, within(0.5));
    }

    @Test
    void aStopReachedIsPassedAndItsDwellNoLongerDelaysLaterStops() {
        RouteProgress start = ProgressTracker.update(null, position("R-1", T0, 0, 0), square);

        RouteProgress atS1 = ProgressTracker.update(start, position("R-1", T0.plusSeconds(100), 1000, 0), square);

        assertThat(atS1.getStops().get(0).getPassed()).isTrue();
        assertThat(atS1.getStops().get(0).getEta()).isNull();
        // 1000 m to S2 at the smoothed speed (still 10 m/s: this leg was driven at exactly 10 m/s).
        assertThat(atS1.getStops().get(1).getEta()).isEqualTo(T0.plusSeconds(200));
    }

    @Test
    void theSpeedEstimateFollowsObservedProgress() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 0, 0), square);
        for (int i = 1; i <= 6; i++) { // 150 m every 10 s: 15 m/s, faster than planned
            progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(10L * i), 150 * i, 0), square);
        }

        assertThat(progress.getSpeedEstimateMps()).isBetween(13.0, 15.0);
    }

    @Test
    void aFixFarFromThePathIsOffRouteAndHoldsProgress() {
        RouteProgress at300 = ProgressTracker.update(null, position("R-1", T0, 300, 0), square);

        RouteProgress away = ProgressTracker.update(at300, position("R-1", T0.plusSeconds(20), 500, 400), square);

        assertThat(away.getOffRoute()).isTrue();
        assertThat(away.getDistanceAlongM()).isCloseTo(300, within(0.5));
    }

    @Test
    void aFixNearACrossingLegKeepsTheTruckOnItsOwnLeg() {
        RoutePlan crossing = Plans.crossing();
        RouteProgress at900 = ProgressTracker.update(null, position("R-X", T0, 900, 0), crossing);

        RouteProgress next = ProgressTracker.update(at900, position("R-X", T0.plusSeconds(10), 1000, 55), crossing);

        assertThat(next.getDistanceAlongM()).isCloseTo(1000, within(0.5));
    }

    @Test
    void aFixThrownTowardsTheLegAfterAStopDoesNotPassTheStopBeforeTheTruckGetsThere() {
        // S2 is 100 m back south of S1 and 30 m east, so the leg after S1 runs close to the leg before it.
        RoutePlan hairpin = Plans.plan("R-H", Plans.at(1000, 0), Plans.at(900, 30));
        RouteProgress at900 = ProgressTracker.update(null, position("R-H", T0, 900, 0), hairpin);

        RouteProgress next = ProgressTracker.update(at900, position("R-H", T0.plusSeconds(5), 950, 20), hairpin);

        assertThat(next.getDistanceAlongM()).isCloseTo(950, within(0.5));
        assertThat(next.getStops().getFirst().getPassed()).isFalse();
    }

    @Test
    void aDriverWhoGoesToALaterStopFirstHasProgressCarryOnFromThatStop() {
        // Planned: depot, S1 1 km north, S2 1 km north and 1 km east, S3 1 km east, depot; 1000 m legs.
        // Driven: S2 first, straight across, then back to S1, then S3, then the depot.
        RoutePlan loop = Plans.plan("R-L", Plans.at(1000, 0), Plans.at(1000, 1000), Plans.at(0, 1000));
        RouteProgress progress = ProgressTracker.update(null, position("R-L", T0, 0, 0), loop);
        Instant t = T0;
        for (int k = 1; k <= 14; k++) { // the diagonal, 100 m every 10 s
            t = t.plusSeconds(10);
            progress = ProgressTracker.update(progress, position("R-L", t, 70.7 * k, 70.7 * k), loop);
            if (k == 13) {
                assertThat(progress.getOffRoute()).isTrue();
                assertThat(progress.getDistanceAlongM()).as("held where it left the path").isLessThan(150);
            }
        }

        assertThat(progress.getDistanceAlongM()).as("at S2").isCloseTo(2000, within(0.5));
        assertThat(progress.getOffRoute()).isFalse();
        assertThat(progress.getStops()).extracting(StopProgress::getPassed).containsExactly(true, true, false);
        assertThat(progress.getStops().get(1).getReachedAt()).isEqualTo(t);

        for (int k = 1; k <= 10; k++) { // back west to S1
            t = t.plusSeconds(10);
            progress = ProgressTracker.update(progress, position("R-L", t, 1000, 1000 - 100 * k), loop);
        }
        assertThat(progress.getDistanceAlongM()).as("never backwards").isCloseTo(2000, within(0.5));
        for (int k = 1; k <= 14; k++) { // then across to S3
            t = t.plusSeconds(10);
            progress = ProgressTracker.update(progress, position("R-L", t, 1000 - 70.7 * k, 70.7 * k), loop);
        }
        assertThat(progress.getDistanceAlongM()).as("at S3").isCloseTo(3000, within(0.5));
        for (int k = 1; k <= 10; k++) { // and home along the last leg
            t = t.plusSeconds(10);
            progress = ProgressTracker.update(progress, position("R-L", t, 0, 1000 - 100 * k), loop);
        }
        assertThat(progress.getStatus()).isEqualTo(RouteStatus.COMPLETED);
    }

    @Test
    void oneFixThrownNearALaterStopDoesNotMoveProgress() {
        RoutePlan loop = Plans.plan("R-L", Plans.at(1000, 0), Plans.at(1000, 1000), Plans.at(0, 1000));
        RouteProgress at500 = ProgressTracker.update(null, position("R-L", T0, 500, 0), loop);

        RouteProgress jumped = ProgressTracker.update(at500, position("R-L", T0.plusSeconds(1), 1000, 990), loop);

        assertThat(jumped.getOffRoute()).isTrue();
        assertThat(jumped.getDistanceAlongM()).isCloseTo(500, within(0.5));
    }

    @Test
    void aTruckOffItsPathThatCrossesALaterLegAwayFromAnyStopStaysWhereItLeftThePath() {
        RoutePlan loop = Plans.plan("R-L", Plans.at(1000, 0), Plans.at(1000, 1000), Plans.at(0, 1000));
        RouteProgress progress = ProgressTracker.update(null, position("R-L", T0, 500, 0), loop);
        for (int k = 1; k <= 11; k++) { // east from the first leg, across the S2-S3 leg halfway along it
            progress = ProgressTracker.update(progress, position("R-L", T0.plusSeconds(10L * k), 500, 100 * k), loop);
        }

        assertThat(progress.getOffRoute()).isTrue();
        assertThat(progress.getDistanceAlongM()).isCloseTo(500, within(0.5));
    }

    @Test
    void aTruckParkedAtAStopGetsHistoryEtasFromTheEndOfItsDwellButTheNaiveEtaDoesNot() {
        TravelTimes stopsTakeLonger = everywhere(100).withDwellFactor(1.25); // 150 s for a 120 s dwell
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 900, 0), squarePath,
                stopsTakeLonger);
        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(10), 1000, 0), squarePath,
                stopsTakeLonger);
        assertThat(progress.getStops().get(0).getReachedAt()).isEqualTo(T0.plusSeconds(10));

        RouteProgress parked = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(40), 1000, 2),
                squarePath, stopsTakeLonger);
        RouteProgress overstayed = ProgressTracker.update(parked, position("R-1", T0.plusSeconds(200), 1000, 2),
                squarePath, stopsTakeLonger);
        RouteProgress drivenOff = ProgressTracker.update(parked, position("R-1", T0.plusSeconds(50), 1000, 100),
                squarePath, stopsTakeLonger);

        // Parked 2 m from S1, so matched to it: 1000 m to S2 at 100 s/km, after the 150 - 30 = 120 s still to go.
        assertThat(parked.getStops().get(1).getHistoryEta()).isEqualTo(T0.plusSeconds(40 + 120 + 100));
        assertThat(parked.getStops().get(1).getEta()).as("naive: 1000 m at 10 m/s, no dwell left")
                .isEqualTo(T0.plusSeconds(40 + 100));
        assertThat(overstayed.getStops().get(1).getHistoryEta()).isEqualTo(T0.plusSeconds(200 + 100));
        assertThat(drivenOff.getStops().get(1).getHistoryEta()).as("100 m on, so no longer parked")
                .isCloseTo(T0.plusSeconds(50).plusMillis(90_000), within(5, ChronoUnit.MILLIS));
    }

    @Test
    void whenAStopWasReachedBeforeTheFirstFixNobodyKnowsHowLongTheTruckHasBeenThere() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 1000, 0), squarePath, history);

        assertThat(progress.getStops().get(0).getPassed()).isTrue();
        assertThat(progress.getStops().get(0).getReachedAt()).isNull();
        assertThat(progress.getStops().get(1).getHistoryEta()).as("1000 m at 100 s/km, and no dwell to finish")
                .isEqualTo(T0.plusSeconds(100));
    }

    @Test
    void drivingTheWholeRouteCompletesIt() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 0, 0), square);
        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(100), 1000, 0), square);
        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(200), 1000, 1000), square);
        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(350), 0, 0), square);

        assertThat(progress.getStatus()).isEqualTo(RouteStatus.COMPLETED);
        assertThat(progress.getStops()).allMatch(s -> s.getPassed());
    }

    @Test
    void aPositionThatIsNotNewerProducesNothing() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 100, 0), square);

        assertThat(ProgressTracker.update(progress, position("R-1", T0, 110, 0), square)).isNull();
        assertThat(ProgressTracker.update(progress, position("R-1", T0.minus(Duration.ofSeconds(5)), 90, 0), square))
                .isNull();
    }

    @Test
    void withoutTravelTimesThereAreNoHistoryEtas() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 0, 0), square);

        assertThat(progress.getStops()).extracting(StopProgress::getHistoryEta).containsOnlyNulls();
        assertThat(progress.getTravelTimesVersion()).isNull();
    }

    @Test
    void withTravelTimesEveryStopAheadHasAHistoryEtaToo() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 0, 0), squarePath, history);

        assertThat(progress.getStops()).extracting(StopProgress::getHistoryEta)
                .containsExactly(T0.plusSeconds(100), T0.plusSeconds(100 + 120 + 100));
        assertThat(progress.getStops()).extracting(StopProgress::getEta).as("the naive ETAs are still there")
                .containsExactly(T0.plusSeconds(100), T0.plusSeconds(100 + 120 + 100));
        assertThat(progress.getTravelTimesVersion()).isEqualTo("test-1");
        assertThat(progress.getStops()).extracting(StopProgress::getWindowStart).as("no windows before calibration")
                .containsOnlyNulls();
    }

    @Test
    void onceWindowsAreCalibratedEveryHistoryEtaHasOneForHowFarAheadItPutsTheStop() {
        EtaWindows windows = new EtaWindows(0.9, List.of(
                new EtaWindows.Bin(0, 500, -150, 60),      // under 5 minutes ahead
                new EtaWindows.Bin(5, 500, -60, 240)));    // 5 minutes or more
        TravelTimes calibrated = everywhere(100).withWindows(windows);

        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 0, 0), squarePath, calibrated);

        StopProgress first = progress.getStops().get(0);    // 100 s ahead
        StopProgress second = progress.getStops().get(1);   // 320 s ahead
        assertThat(first.getWindowStart()).as("not before now").isEqualTo(T0);
        assertThat(first.getWindowEnd()).isEqualTo(T0.plusSeconds(160));
        assertThat(second.getWindowStart()).isEqualTo(T0.plusSeconds(260));
        assertThat(second.getWindowEnd()).isEqualTo(T0.plusSeconds(560));

        RouteProgress atFirstStop = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(100), 1000, 0),
                squarePath, calibrated);
        assertThat(atFirstStop.getStops().get(0).getWindowStart()).as("a passed stop has none").isNull();
        assertThat(atFirstStop.getStops().get(1).getWindowStart()).isNotNull();
    }

    @Test
    void aTruckSlowerThanTheHistoryGetsLaterHistoryEtas() {
        // From 100 m to 900 m up the first leg at 5 m/s, a fix every 10 s: twice the history's time.
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 100, 0), squarePath, history);
        for (int i = 1; i <= 16; i++) {
            progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(10L * i), 100 + 50 * i, 0),
                    squarePath, history);
        }

        assertThat(progress.getDrivenSeconds()).isEqualTo(160);
        assertThat(progress.getExpectedDrivenSeconds()).isCloseTo(80, within(0.01));
        double factor = (160 + HistoryEta.PRIOR_SECONDS) / (80 + HistoryEta.PRIOR_SECONDS);
        Instant now = T0.plusSeconds(160);
        assertThat(progress.getStops().get(0).getHistoryEta()) // S1 is 100 m on
                .isCloseTo(now.plusMillis(Math.round(10 * factor * 1000)), within(5, ChronoUnit.MILLIS));
        assertThat(progress.getStops().get(1).getHistoryEta()) // then the dwell, and 1000 m to S2
                .isCloseTo(now.plusMillis(Math.round((110 * factor + 120) * 1000)), within(5, ChronoUnit.MILLIS));
    }

    @Test
    void timeParkedAtAStopOrAtTheStartIsNotDriving() {
        RouteProgress atDepot = ProgressTracker.update(null, position("R-1", T0, 0, 0), squarePath, history);
        atDepot = ProgressTracker.update(atDepot, position("R-1", T0.plusSeconds(60), 0, 0), squarePath, history);
        RouteProgress atS1 = ProgressTracker.update(null, position("R-1", T0, 1000, 0), squarePath, history);
        for (int i = 1; i <= 12; i++) {
            atS1 = ProgressTracker.update(atS1, position("R-1", T0.plusSeconds(10L * i), 1000, 0), squarePath,
                    history);
        }

        assertThat(atDepot.getDrivenSeconds()).isZero();
        assertThat(atS1.getDrivenSeconds()).isZero();
    }

    @Test
    void aTruckParkedAtAStopIsNotDrivingAfterAGpsJumpHasPushedItsProgressOn() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 800, 0), squarePath, history);
        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(10), 900, 0), squarePath, history);
        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(20), 1000, 0), squarePath,
                history);
        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(30), 1000, 90), squarePath,
                history); // a jump onto the next leg; progress never goes back
        for (int i = 4; i <= 15; i++) { // parked at S1 for two minutes
            progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(10L * i), 1000, 2), squarePath,
                    history);
        }

        assertThat(progress.getDistanceAlongM()).isCloseTo(1090, within(0.5));
        assertThat(progress.getDrivenSeconds()).as("800 m to 900 m only").isEqualTo(10);
        assertThat(progress.getExpectedDrivenSeconds()).isCloseTo(10, within(0.01));
    }

    @Test
    void aSilenceOfMoreThanAMinuteIsNotDriving() {
        RouteProgress progress = ProgressTracker.update(null, position("R-1", T0, 200, 0), squarePath, history);

        progress = ProgressTracker.update(progress, position("R-1", T0.plusSeconds(90), 500, 0), squarePath, history);

        assertThat(progress.getDrivenSeconds()).isZero();
        assertThat(progress.getDistanceAlongM()).isCloseTo(500, within(0.5));
    }
}
