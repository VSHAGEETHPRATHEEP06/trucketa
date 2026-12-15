package io.github.vshageethpratheep06.trucketa.tracking.topology;

import static io.github.vshageethpratheep06.trucketa.tracking.Pings.T0;
import static io.github.vshageethpratheep06.trucketa.tracking.Pings.ping;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.tracking.Plans;
import io.github.vshageethpratheep06.trucketa.tracking.Segments;

/** Runs the real topology in memory: no broker, no Schema Registry. */
class TrackingTopologyTest {

    private TestTopology topology;
    private TestInputTopic<String, GpsPing> gpsRaw;
    private TestInputTopic<String, RoutePlan> routePlans;
    private TestOutputTopic<String, RoutePosition> routePositions;
    private TestOutputTopic<String, RouteProgress> routeProgress;
    private TestOutputTopic<String, StopEvent> stopEvents;

    @BeforeEach
    void setUp() {
        topology = new TestTopology("tracking-topology-test");
        gpsRaw = topology.gpsRaw;
        routePlans = topology.routePlans;
        routePositions = topology.routePositions;
        routeProgress = topology.routeProgress;
        stopEvents = topology.stopEvents;
    }

    @AfterEach
    void tearDown() {
        topology.close();
    }

    @Test
    void aBacklogUploadedAfterTheLiveFixDoesNotMoveTheTruckBackwards() {
        gpsRaw.pipeInput("R-1", ping("p1", "R-1", T0, 6.900, 79.850));
        gpsRaw.pipeInput("R-1", ping("p3", "R-1", T0.plusSeconds(20), 6.902, 79.852)); // live fix after a gap
        gpsRaw.pipeInput("R-1", ping("p2", "R-1", T0.plusSeconds(10), 6.901, 79.851)); // backlog, arrives last

        RoutePosition latest = routePositions.readKeyValuesToMap().get("R-1");

        assertThat(latest.getLastPingId()).isEqualTo("p3");
        assertThat(latest.getLat()).isEqualTo(6.902);
        assertThat(latest.getPingCount()).isEqualTo(3);
        assertThat(latest.getOutOfOrderCount()).isEqualTo(1);
    }

    @Test
    void recordsCarryDeviceTimeNotArrivalTime() {
        // Kafka received the fix an hour after the device took it.
        gpsRaw.pipeInput("R-1", ping("p1", "R-1", T0, 6.900, 79.850), T0.plusSeconds(3600));

        TestRecord<String, RoutePosition> out = routePositions.readRecord();

        assertThat(out.getRecordTime()).isEqualTo(T0);
    }

    @Test
    void routesAreTrackedIndependently() {
        gpsRaw.pipeInput("R-1", ping("a1", "R-1", T0, 6.90, 79.85));
        gpsRaw.pipeInput("R-2", ping("b1", "R-2", T0.plusSeconds(5), 7.29, 80.63));

        Map<String, RoutePosition> latest = routePositions.readKeyValuesToMap();

        assertThat(latest).containsOnlyKeys("R-1", "R-2");
        assertThat(latest.get("R-2").getLat()).isEqualTo(7.29);
        assertThat(latest.get("R-1").getPingCount()).isEqualTo(1);
    }

    @Test
    void aFixTheDeviceSentAgainIsDroppedBeforeItIsCounted() {
        gpsRaw.pipeInput("R-1", ping("p1", "R-1", T0, 6.900, 79.850));
        gpsRaw.pipeInput("R-1", ping("p2", "R-1", T0.plusSeconds(10), 6.901, 79.851));
        // The device missed the acknowledgement for p1 and sent it again 30 s later.
        gpsRaw.pipeInput("R-1", receivedLater(ping("p1", "R-1", T0, 6.900, 79.850), Duration.ofSeconds(30)));

        List<RoutePosition> updates = routePositions.readValuesToList();

        assertThat(updates).as("one update per fix, none for the copy").hasSize(2);
        assertThat(updates.getLast().getPingCount()).isEqualTo(2);
        assertThat(updates.getLast().getOutOfOrderCount()).isZero();
        assertThat(topology.resentFixesDropped()).isEqualTo(1);
    }

    @Test
    void aCopyReceivedLaterThanTheResendWindowIsCountedAsALateFix() {
        gpsRaw.pipeInput("R-1", ping("p1", "R-1", T0, 6.900, 79.850));
        gpsRaw.pipeInput("R-1", ping("p2", "R-1", T0.plusSeconds(10), 6.901, 79.851));
        gpsRaw.pipeInput("R-1", receivedLater(ping("p1", "R-1", T0, 6.900, 79.850),
                TestTopology.RESEND_WINDOW.plusSeconds(1)));

        RoutePosition latest = routePositions.readKeyValuesToMap().get("R-1");

        assertThat(latest.getLastPingId()).isEqualTo("p2");
        assertThat(latest.getPingCount()).isEqualTo(3);
        assertThat(latest.getOutOfOrderCount()).isEqualTo(1);
        assertThat(topology.resentFixesDropped()).isZero();
    }

    @Test
    void theSamePingIdFromAnotherTruckOrAtAnotherDeviceTimeIsANewFix() {
        gpsRaw.pipeInput("R-1", ping("p1", "R-1", T0, 6.900, 79.850));
        gpsRaw.pipeInput("R-2", ping("p1", "R-2", T0, 7.290, 80.630)); // another truck's device uses the same ids
        gpsRaw.pipeInput("R-1", ping("p2", "R-1", T0.plusSeconds(5), 6.901, 79.851));
        gpsRaw.pipeInput("R-1", ping("p1", "R-1", T0.plusSeconds(10), 6.902, 79.852)); // id reused after a restart

        Map<String, RoutePosition> latest = routePositions.readKeyValuesToMap();

        assertThat(latest.get("R-1").getPingCount()).isEqualTo(3);
        assertThat(latest.get("R-1").getLat()).isEqualTo(6.902);
        assertThat(latest.get("R-2").getPingCount()).isEqualTo(1);
        assertThat(topology.resentFixesDropped()).isZero();
    }

    @Test
    void aPlannedRouteGetsProgressAndAnEtaForEveryStop() {
        routePlans.pipeInput("R-1", Plans.square(), T0.minusSeconds(60));
        gpsRaw.pipeInput("R-1", fix("p1", T0, 0, 0));
        gpsRaw.pipeInput("R-1", fix("p2", T0.plusSeconds(50), 500, 0));

        RouteProgress progress = routeProgress.readKeyValuesToMap().get("R-1");

        assertThat(progress.getDistanceAlongM()).isBetween(495.0, 505.0);
        assertThat(progress.getStops()).hasSize(2);
        // 500 m to S1 at 10 m/s, from the fix's device time.
        assertThat(progress.getStops().get(0).getEta()).isEqualTo(T0.plusSeconds(100));
    }

    @Test
    void aRouteWithoutAPlanHasAPositionButNoProgress() {
        gpsRaw.pipeInput("R-9", ping("p1", "R-9", T0, 6.90, 79.85));

        assertThat(routePositions.isEmpty()).isFalse();
        assertThat(routeProgress.isEmpty()).isTrue();
        assertThat(stopEvents.isEmpty()).isTrue();
    }

    @Test
    void aTruckStoppedAtItsNextStopIsConfirmedArrivedOnStopEvents() {
        routePlans.pipeInput("R-1", Plans.square(), T0.minusSeconds(60));
        for (int s = 1; s <= 100; s++) {                                   // 10 m/s north, reaches S1 at 100 s
            gpsRaw.pipeInput("R-1", fix("p" + s, T0.plusSeconds(s), 10.0 * s, 0, 10.0));
        }
        for (int s = 101; s <= 170; s++) {                                 // parked at S1
            gpsRaw.pipeInput("R-1", fix("p" + s, T0.plusSeconds(s), 1000, 0, 0.0));
        }

        List<TestRecord<String, StopEvent>> events = stopEvents.readRecordsToList();

        assertThat(events).extracting(r -> r.value().getStopId() + " " + r.value().getState())
                .containsExactly("S1 APPROACHING", "S1 AT_STOP");
        TestRecord<String, StopEvent> arrival = events.getLast();
        assertThat(arrival.key()).isEqualTo("R-1");
        assertThat(arrival.value().getEventTime()).isEqualTo(T0.plusSeconds(101));
        assertThat(arrival.getRecordTime()).as("the device time that confirmed it").isEqualTo(T0.plusSeconds(161));
        assertThat(arrival.value().getState()).isEqualTo(StopState.AT_STOP);
    }

    /** The same fix, as the ingest API stamps it when it receives it again {@code later}. */
    private static GpsPing receivedLater(GpsPing fix, Duration later) {
        fix.setReceivedTime(fix.getReceivedTime().plus(later));
        return fix;
    }

    private static GpsPing fix(String pingId, Instant deviceTime, double northM, double eastM) {
        return fix(pingId, deviceTime, northM, eastM, 10.0);
    }

    private static GpsPing fix(String pingId, Instant deviceTime, double northM, double eastM, double speedMps) {
        LatLon point = Plans.at(northM, eastM);
        return ping(pingId, "R-1", deviceTime, point.getLat(), point.getLon(), speedMps);
    }

    @Test
    void onceSegmentTravelTimesArePublishedProgressHasHistoryEtas() {
        routePlans.pipeInput("R-1", Plans.square()); // S1 1 km north of the depot
        LatLon depot = Plans.at(0, 0);
        LatLon on = Plans.at(100, 0);
        gpsRaw.pipeInput("R-1", ping("p1", "R-1", T0, depot.getLat(), depot.getLon()));
        assertThat(routeProgress.readValue().getStops()).extracting(StopProgress::getHistoryEta).containsOnlyNulls();

        topology.segmentTravelTimes.pipeInput(Segments.CITY, Segments.uniform(Segments.CITY, "2026-12-11", 100));
        gpsRaw.pipeInput("R-1", ping("p2", "R-1", T0.plusSeconds(10), on.getLat(), on.getLon()));

        RouteProgress progress = routeProgress.readValue();
        assertThat(progress.getTravelTimesVersion()).isEqualTo("2026-12-11");
        assertThat(progress.getStops().getFirst().getHistoryEta()) // 900 m at 100 s/km
                .isCloseTo(T0.plusSeconds(10 + 90), within(1, ChronoUnit.SECONDS));
    }
}
