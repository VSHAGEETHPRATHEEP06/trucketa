package io.github.vshageethpratheep06.trucketa.tracking.topology;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.avro.specific.SpecificRecord;
import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.tracking.Pings;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.SimulatedRun;

/**
 * A device that misses the acknowledgement of an upload sends the same fixes again (ADR 0013). Simulated trips
 * whose devices do that must give exactly the same positions, progress and stop events as the same trips without
 * the copies.
 */
class DeviceResendsTest {

    private static final int TRIPS = 8;
    private static final long SEED = 20_261_212L;
    /** Five times the simulator's default, for plenty of copies, resent backlogs included. */
    private static final double RESEND_PROBABILITY = 0.05;

    @Test
    void tripsWhoseDevicesResendUploadsGiveTheSameResultsAsTheSameTripsWithoutTheCopies() {
        Conditions conditions = Conditions.realistic().withResends(RESEND_PROBABILITY);
        List<RoutePlan> plans = new ArrayList<>();
        List<GpsPing> received = new ArrayList<>();
        for (int trip = 0; trip < TRIPS; trip++) {
            SimulatedRun run = SimulatedRun.simulate(trip, conditions, SEED + trip);
            plans.add(run.plan());
            for (SimulatedRun.Upload upload : run.uploads()) {
                upload.fixes().forEach(fix -> received.add(asReceived(run.plan(), fix, upload)));
            }
        }
        // The trips run at the same time: interleave them in the order the platform received their uploads. The
        // sort is stable, so each upload keeps its own order.
        received.sort(Comparator.comparing(GpsPing::getReceivedTime));
        Set<String> seen = new HashSet<>();
        List<GpsPing> firstCopies = received.stream().filter(fix -> seen.add(fix.getPingId())).toList();
        long copies = received.size() - firstCopies.size();

        Output withCopies = run(plans, received, "device-resends-with-copies");
        Output withoutCopies = run(plans, firstCopies, "device-resends-without-copies");

        assertThat(copies).as("copies sent").isGreaterThan(500);
        assertThat(withCopies.dropped()).as("copies dropped").isEqualTo(copies);
        assertThat(withoutCopies.dropped()).as("first copies dropped").isZero();
        assertThat(withCopies.stopEvents()).isNotEmpty().isEqualTo(withoutCopies.stopEvents());
        assertThat(withCopies.positions()).isEqualTo(withoutCopies.positions());
        assertThat(withCopies.progress()).isEqualTo(withoutCopies.progress());
    }

    /**
     * Every record the topology wrote, as Avro's JSON text of all its fields. Text, because Avro's generated equals
     * fails on a nullable timestamp ({@code StopProgress.eta}).
     */
    private record Output(List<String> positions, List<String> progress, List<String> stopEvents, long dropped) {
    }

    private static Output run(List<RoutePlan> plans, List<GpsPing> fixes, String scope) {
        try (TestTopology topology = new TestTopology(scope)) {
            plans.forEach(plan -> topology.routePlans.pipeInput(plan.getRouteId(), plan, Pings.T0.minusSeconds(60)));
            fixes.forEach(fix -> topology.gpsRaw.pipeInput(fix.getRouteId(), fix));
            return new Output(text(topology.routePositions.readValuesToList()),
                    text(topology.routeProgress.readValuesToList()), text(topology.stopEvents.readValuesToList()),
                    topology.resentFixesDropped());
        }
    }

    private static List<String> text(List<? extends SpecificRecord> records) {
        return records.stream().map(Object::toString).toList();
    }

    /** The fix as the ingest API writes it to {@code gps-raw}, stamped with the time it received the upload. */
    private static GpsPing asReceived(RoutePlan plan, ArrivalTracker.Fix fix, SimulatedRun.Upload upload) {
        return GpsPing.newBuilder()
                .setPingId(fix.pingId())
                .setRouteId(plan.getRouteId())
                .setTruckId(plan.getTruckId())
                .setDeviceTime(fix.deviceTime())
                .setReceivedTime(upload.at())
                .setLat(fix.lat())
                .setLon(fix.lon())
                .setSpeedMps(fix.speedMps())
                .build();
    }
}
