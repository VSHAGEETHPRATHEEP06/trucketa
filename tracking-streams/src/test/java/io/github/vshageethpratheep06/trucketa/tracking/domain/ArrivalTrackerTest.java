package io.github.vshageethpratheep06.trucketa.tracking.domain;

import static io.github.vshageethpratheep06.trucketa.tracking.Pings.T0;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.contracts.RouteArrivals;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.contracts.StopTracking;
import io.github.vshageethpratheep06.trucketa.tracking.Plans;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Fix;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Settings;

/** S1 is 1 km north of the depot and S2 1 km east of S1 ({@link Plans#square()}). One fix per second. */
class ArrivalTrackerTest {

    private final RoutePlan plan = Plans.square();
    private RouteArrivals state;
    private final List<StopEvent> events = new ArrayList<>();

    @Test
    void aTruckStoppedAtTheNextStopForTheDwellHasArrivedThere() {
        Script truck = new Script().driveTo(1000, 0);          // fixes 1..100, reaches S1 at 100 s
        int parked = truck.now() + 1;
        truck.stay(90).driveTo(1000, 1000);                    // leaves at 191 s, east towards S2

        feed(new ArrivalTracker(Settings.defaults()), truck.fixes());

        assertThat(eventsFor("S1")).extracting(StopEvent::getState)
                .containsExactly(StopState.APPROACHING, StopState.AT_STOP, StopState.DEPARTED);
        StopEvent arrival = only("S1", StopState.AT_STOP);
        assertThat(arrival.getEventTime()).isEqualTo(T0.plusSeconds(parked));
        assertThat(arrival.getConfirmedTime()).isEqualTo(T0.plusSeconds(parked + 60));
        assertThat(arrival.getOutOfSequence()).isFalse();
        assertThat(arrival.getFromBacklog()).isFalse();
        assertThat(arrival.getDistanceM()).isLessThan(1.0);
        StopEvent departure = only("S1", StopState.DEPARTED);
        assertThat(departure.getEventTime()).as("its last stopped fix").isEqualTo(T0.plusSeconds(parked + 89));
        assertThat(departure.getDwellSeconds()).isEqualTo(89.0);
        assertThat(departure.getPlannedDwellSeconds()).as("the plan's, to compare with").isEqualTo(120);
    }

    @Test
    void aRedLightJustPastTheStopIsNotMoreTimeAtTheStop() {
        Script truck = new Script().driveTo(1000, 0);
        int parked = truck.now() + 1;
        truck.stay(90).driveTo(1000, 60).stay(40).driveTo(1000, 1000); // red light 60 m on, inside departM

        feed(new ArrivalTracker(Settings.defaults()), truck.fixes());

        StopEvent departure = only("S1", StopState.DEPARTED);
        assertThat(departure.getEventTime()).as("its last stopped fix at the stop, not at the light")
                .isEqualTo(T0.plusSeconds(parked + 89));
        assertThat(departure.getDwellSeconds()).isEqualTo(89.0);
    }

    @Test
    void aRedLightJustBeforeTheStopIsTooShortToBeTheArrival() {
        Script truck = new Script().driveTo(940, 0).stay(40).driveTo(1000, 0); // red light 60 m before S1
        int parked = truck.now() + 1;
        truck.stay(90);

        feed(new ArrivalTracker(Settings.defaults()), truck.fixes());

        assertThat(only("S1", StopState.AT_STOP).getEventTime()).isEqualTo(T0.plusSeconds(parked));
    }

    @Test
    void drivingPastAStopIsNotAnArrival() {
        Script truck = new Script().from(0, 970).driveTo(2000, 970); // passes S2 at 30 m without stopping

        feed(new ArrivalTracker(Settings.defaults()), truck.fixes());

        assertThat(eventsFor("S2")).extracting(StopEvent::getState)
                .containsExactly(StopState.APPROACHING, StopState.EN_ROUTE);
    }

    @Test
    void waitingBesideALaterStopIsNotAnArrivalUnlessItLastsTheLongerDwell() {
        Script truck = new Script().from(1000, 970).stay(90); // beside S2, before S1: S2 is not next in the plan
        ArrivalTracker tracker = new ArrivalTracker(Settings.defaults());

        feed(tracker, truck.fixes());
        assertThat(eventsFor("S2")).extracting(StopEvent::getState).doesNotContain(StopState.AT_STOP);

        feed(tracker, truck.stay(40).fixes().subList(90, 130));
        StopEvent arrival = only("S2", StopState.AT_STOP);
        assertThat(arrival.getOutOfSequence()).isTrue();
        assertThat(arrival.getDwellSeconds()).isEqualTo(120.0);
    }

    @Test
    void gpsJumpsWhileParkedNeitherMoveTheStopNorEndIt() {
        Script truck = new Script().driveTo(1000, 0).stayWithJumps(200, 20, 80);

        feed(new ArrivalTracker(Settings.defaults()), truck.fixes());

        assertThat(eventsFor("S1")).extracting(StopEvent::getState)
                .containsExactly(StopState.APPROACHING, StopState.AT_STOP);
        assertThat(only("S1", StopState.AT_STOP).getDistanceM()).isLessThan(1.0);
    }

    @Test
    void aStopUploadedLateAfterASignalLossIsStillConfirmedInDeviceTimeOrder() {
        List<Fix> arrivalOrder = signalLostWhileParked();

        feed(new ArrivalTracker(Settings.defaults()), arrivalOrder);

        StopEvent arrival = only("S1", StopState.AT_STOP);
        assertThat(arrival.getEventTime()).isEqualTo(T0.plusSeconds(101));
        assertThat(arrival.getConfirmedTime()).isEqualTo(T0.plusSeconds(161));
        assertThat(arrival.getFromBacklog()).isTrue();
        assertThat(only("S1", StopState.DEPARTED).getEventTime()).isEqualTo(T0.plusSeconds(190));
        assertThat(state.getLateFixes()).isZero();
        assertThat(state.getHeld()).isEmpty();
    }

    @Test
    void withoutHoldingForTheBacklogTheSameStopIsMissed() {
        Settings noHold = new Settings(75, 500, 750, 1.0, 3.0, Duration.ofSeconds(60), Duration.ofSeconds(120), 5,
                50, 100, 2, Duration.ofSeconds(10), Duration.ZERO, 900);

        feed(new ArrivalTracker(noHold), signalLostWhileParked());

        assertThat(eventsFor("S1")).extracting(StopEvent::getState).doesNotContain(StopState.AT_STOP);
        assertThat(state.getLateFixes()).isEqualTo(109);
    }

    @Test
    void aSignalLostAgainRightAfterItCameBackStillWaitsForTheSecondBacklog() {
        List<Fix> fixes = new Script().driveTo(1000, 0).stay(90).driveTo(1000, 400).fixes();
        List<Fix> arrivalOrder = new ArrayList<>(fixes.subList(0, 90));   // up to 90 s
        arrivalOrder.add(fixes.get(101));                                  // back at 102 s, live
        arrivalOrder.addAll(fixes.subList(90, 101));                       // its backlog, 91..101 s
        arrivalOrder.add(fixes.get(214));                                  // lost again at once; back at 215 s
        arrivalOrder.addAll(fixes.subList(102, 214));                      // the stay, 103..214 s
        arrivalOrder.addAll(fixes.subList(215, fixes.size()));             // live again from 216 s

        feed(new ArrivalTracker(Settings.defaults()), arrivalOrder);

        StopEvent arrival = only("S1", StopState.AT_STOP);
        assertThat(arrival.getEventTime()).isEqualTo(T0.plusSeconds(101));
        assertThat(arrival.getConfirmedTime()).isEqualTo(T0.plusSeconds(161));
        assertThat(arrival.getFromBacklog()).isTrue();
        assertThat(state.getLateFixes()).isZero();
        assertThat(state.getHeld()).isEmpty();
    }

    @Test
    void whenNeitherBacklogComesFixesAreHeldOnlyForHoldForAfterTheFirstReturn() {
        List<Fix> fixes = new Script().driveTo(1000, 0).stay(90).driveTo(1000, 400).fixes();
        List<Fix> arrivalOrder = new ArrayList<>(fixes.subList(0, 90));   // up to 90 s
        arrivalOrder.add(fixes.get(101));                                  // back at 102 s; no backlog
        arrivalOrder.addAll(fixes.subList(119, 132));                      // lost again; back at 120 s, live to 132 s
        ArrivalTracker tracker = new ArrivalTracker(Settings.defaults());

        feed(tracker, arrivalOrder.subList(0, arrivalOrder.size() - 1));
        assertThat(state.getHeld()).as("up to 131 s, under 30 s after the first return").hasSize(13);
        feed(tracker, arrivalOrder.subList(arrivalOrder.size() - 1, arrivalOrder.size()));
        assertThat(state.getHeld()).as("at 132 s, 30 s after it").isEmpty();
        assertThat(state.getLastFixTime()).isEqualTo(T0.plusSeconds(132));
    }

    @Test
    void aFixOlderThanOneAlreadyAppliedIsOnlyCounted() {
        List<Fix> fixes = new Script().driveTo(100, 0).fixes();
        ArrivalTracker tracker = new ArrivalTracker(Settings.defaults());

        feed(tracker, fixes);
        Fix old = fixes.get(4);
        feed(tracker, List.of(new Fix("resent-" + old.pingId(), old.deviceTime(), old.lat(), old.lon(), 10.0)));

        assertThat(state.getLateFixes()).isEqualTo(1);
    }

    @Test
    void whenTheDriverSwapsTwoStopsOnlyTheFirstOfThemNeedsTheLongerDwell() {
        RoutePlan threeStops = Plans.plan("R-1", Plans.at(1000, 0), Plans.at(1000, 1000), Plans.at(0, 1000));
        Script truck = new Script()
                .driveTo(1000, 1000).stay(130)  // S2 before S1: out of sequence
                .driveTo(1000, 0).stay(70)      // back for S1, the first stop not yet arrived at
                .driveTo(0, 1000).stay(70);     // S3, the first after the furthest arrived at

        feed(new ArrivalTracker(Settings.defaults()), truck.fixes(), threeStops);

        assertThat(only("S2", StopState.AT_STOP).getOutOfSequence()).isTrue();
        assertThat(only("S1", StopState.AT_STOP).getOutOfSequence()).isFalse();
        assertThat(only("S3", StopState.AT_STOP).getOutOfSequence()).isFalse();
    }

    @Test
    void twoStopsAtOneAddressArriveFromTheSameDwell() {
        RoutePlan twoAtOnePlace = Plans.plan("R-1", Plans.at(1000, 0), Plans.at(1000, 0));
        Script truck = new Script().driveTo(1000, 0).stay(70);

        feed(new ArrivalTracker(Settings.defaults()), truck.fixes(), twoAtOnePlace);

        assertThat(only("S1", StopState.AT_STOP).getConfirmedTime())
                .isEqualTo(only("S2", StopState.AT_STOP).getConfirmedTime());
        assertThat(only("S2", StopState.AT_STOP).getOutOfSequence()).isFalse();
    }

    @Test
    void aNewPlanVersionKeepsTheStateOfStopsStillInIt() {
        ArrivalTracker tracker = new ArrivalTracker(Settings.defaults());
        Script truck = new Script().driveTo(1000, 0).stay(70);
        feed(tracker, truck.fixes());
        RoutePlan v2 = Plans.plan("R-1", Plans.at(1000, 0), Plans.at(0, 1000)); // S2 replaced by a new stop, S3
        v2.setVersion(2);
        v2.getStops().get(1).setStopId("S3");

        state = tracker.accept(state, truck.stay(1).fixes().getLast(), v2).state();

        assertThat(state.getPlanVersion()).isEqualTo(2);
        assertThat(state.getStops()).extracting(StopTracking::getStopId, StopTracking::getState).containsExactly(
                org.assertj.core.groups.Tuple.tuple("S1", StopState.AT_STOP),
                org.assertj.core.groups.Tuple.tuple("S3", StopState.EN_ROUTE));
    }

    /**
     * Parks at S1 at 101 s; the device loses signal after 105 s; the truck leaves at 191 s, east; the signal
     * returns at 215 s. The device sends its live fix first, then the backlog, then carries on live.
     */
    private static List<Fix> signalLostWhileParked() {
        List<Fix> fixes = new Script().driveTo(1000, 0).stay(90).driveTo(1000, 400).fixes();
        List<Fix> arrivalOrder = new ArrayList<>(fixes.subList(0, 105));    // up to 105 s
        arrivalOrder.add(fixes.get(214));                                  // live fix at 215 s
        arrivalOrder.addAll(fixes.subList(105, 214));                      // backlog, 106..214 s
        arrivalOrder.addAll(fixes.subList(215, fixes.size()));             // live again from 216 s
        return arrivalOrder;
    }

    private void feed(ArrivalTracker tracker, List<Fix> fixes) {
        feed(tracker, fixes, plan);
    }

    private void feed(ArrivalTracker tracker, List<Fix> fixes, RoutePlan routePlan) {
        for (Fix fix : fixes) {
            ArrivalTracker.Result result = tracker.accept(state, fix, routePlan);
            state = result.state();
            events.addAll(result.events());
        }
    }

    private List<StopEvent> eventsFor(String stopId) {
        return events.stream().filter(e -> e.getStopId().equals(stopId)).toList();
    }

    private StopEvent only(String stopId, StopState state) {
        List<StopEvent> matching = eventsFor(stopId).stream().filter(e -> e.getState() == state).toList();
        assertThat(matching).as("%s events for %s", state, stopId).hasSize(1);
        return matching.getFirst();
    }

    /** A truck driving at 10 m/s and stopping where it is told, one exact fix per second from T0 + 1 s. */
    private static final class Script {
        private final List<Fix> fixes = new ArrayList<>();
        private double north;
        private double east;

        Script from(double north, double east) {
            this.north = north;
            this.east = east;
            return this;
        }

        Script driveTo(double toNorth, double toEast) {
            double length = Math.hypot(toNorth - north, toEast - east);
            int steps = (int) Math.ceil(length / 10);
            for (int i = 1; i <= steps; i++) {
                double f = Math.min(1, i * 10 / length);
                add(north + (toNorth - north) * f, east + (toEast - east) * f, 10.0);
            }
            north = toNorth;
            east = toEast;
            return this;
        }

        Script stay(int seconds) {
            return stayWithJumps(seconds, Integer.MAX_VALUE, 0);
        }

        /** Stands still, but every {@code every}-th fix lands {@code jumpM} east: a multipath jump. */
        Script stayWithJumps(int seconds, int every, double jumpM) {
            for (int i = 1; i <= seconds; i++) {
                boolean jump = i % every == 0;
                add(north, east + (jump ? jumpM : 0), jump ? 0.2 : 0.0);
            }
            return this;
        }

        /** Seconds after T0 of the last fix. */
        int now() {
            return fixes.size();
        }

        List<Fix> fixes() {
            return fixes;
        }

        private void add(double northM, double eastM, double speedMps) {
            LatLon point = Plans.at(northM, eastM);
            Instant time = T0.plusSeconds(fixes.size() + 1);
            fixes.add(new Fix("f" + (fixes.size() + 1), time, point.getLat(), point.getLon(), speedMps));
        }
    }
}
