package io.github.vshageethpratheep06.trucketa.simulator.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class SimulatedDeviceTest {

    private static final Instant T0 = Instant.parse("2026-12-11T08:00:00Z");
    private static final GeoPoint DEPOT = new GeoPoint(6.9271, 79.8612);

    @Test
    void afterLosingSignalItSendsTheLiveFixFirstThenTheBacklog() {
        var truck = straightNorth(5000, Duration.ZERO);
        // Probability 1: the device goes offline on its first tick, for 3 seconds.
        var device = new SimulatedDevice(truck, Conditions.clean(0).withSignalLoss(1.0, Duration.ofSeconds(3)),
                new Random(1));

        assertThat(device.tick(T0.plusSeconds(1), Duration.ofSeconds(1))).isEmpty();
        assertThat(device.tick(T0.plusSeconds(2), Duration.ofSeconds(1))).isEmpty();
        assertThat(device.tick(T0.plusSeconds(3), Duration.ofSeconds(1))).isEmpty();
        List<SimulatedDevice.Fix> upload = device.tick(T0.plusSeconds(4), Duration.ofSeconds(1));

        assertThat(upload).extracting(SimulatedDevice.Fix::deviceTime).containsExactly(
                T0.plusSeconds(4), T0.plusSeconds(1), T0.plusSeconds(2), T0.plusSeconds(3));
    }

    @Test
    void whenTheAcknowledgementIsLostTheNextUploadSendsTheSameFixesAgainAfterTheLiveOne() {
        var truck = straightNorth(5000, Duration.ZERO);
        // Probability 1: every acknowledgement is lost.
        var device = new SimulatedDevice(truck, Conditions.clean(0).withResends(1.0), new Random(1));

        List<SimulatedDevice.Fix> first = device.tick(T0.plusSeconds(1), Duration.ofSeconds(1));
        List<SimulatedDevice.Fix> second = device.tick(T0.plusSeconds(2), Duration.ofSeconds(1));

        assertThat(first).hasSize(1);
        assertThat(second).hasSize(2);
        assertThat(second.getFirst().deviceTime()).isEqualTo(T0.plusSeconds(2));
        assertThat(second.getLast()).as("the same fix: same id, same device time, same position")
                .isEqualTo(first.getFirst());
    }

    @Test
    void aDeviceThatLosesSignalWhileParkedSendsTheWholeStopLate() {
        var truck = straightNorth(100, Duration.ofSeconds(60)); // arrives at 10 s, leaves at 70 s
        var device = new SimulatedDevice(truck, conditions(0, 0, 1.0), new Random(7));

        List<Instant> silent = new ArrayList<>();
        List<SimulatedDevice.Fix> lateUpload = null;
        Instant lateUploadAt = null;
        for (int s = 1; s <= 120 && lateUpload == null; s++) {
            List<SimulatedDevice.Fix> upload = device.tick(T0.plusSeconds(s), Duration.ofSeconds(1));
            if (upload.isEmpty()) {
                silent.add(T0.plusSeconds(s));
            } else if (upload.size() > 1) {
                lateUpload = upload;
                lateUploadAt = T0.plusSeconds(s);
            }
        }

        assertThat(silent).as("offline from at most 15 s after parking")
                .contains(T0.plusSeconds(25), T0.plusSeconds(69));
        assertThat(lateUploadAt).as("back 10 to 30 s after leaving").isBetween(T0.plusSeconds(80), T0.plusSeconds(100));
        assertThat(lateUpload.getFirst().deviceTime()).isEqualTo(lateUploadAt);
        assertThat(lateUpload.subList(1, lateUpload.size())).extracting(SimulatedDevice.Fix::deviceTime)
                .contains(T0.plusSeconds(30), T0.plusSeconds(69))
                .isSorted();
    }

    @Test
    void aDeviceStandingStillReportsALittleSpeedAndAMovingOneItsRealSpeed() {
        var truck = straightNorth(100, Duration.ofSeconds(60));
        var device = new SimulatedDevice(truck, conditions(0, 0.3, 0), new Random(3));

        List<Double> parked = new ArrayList<>();
        List<Double> driving = new ArrayList<>();
        for (int s = 1; s <= 60; s++) {
            double speed = device.tick(T0.plusSeconds(s), Duration.ofSeconds(1)).getFirst().speedMps();
            (s < 10 ? driving : s > 10 ? parked : new ArrayList<Double>()).add(speed);
        }

        assertThat(parked).allSatisfy(speed -> assertThat(speed).isBetween(0.0, 1.5));
        assertThat(parked.stream().mapToDouble(Double::doubleValue).average().orElseThrow()).isGreaterThan(0.1);
        assertThat(driving).allSatisfy(speed -> assertThat(speed).isBetween(9.0, 11.0));
    }

    @Test
    void aMultipathJumpLandsFarFromTheTruck() {
        var truck = straightNorth(5000, Duration.ZERO);
        var device = new SimulatedDevice(truck, conditions(1.0, 0, 0), new Random(5));

        for (int s = 1; s <= 30; s++) {
            SimulatedDevice.Fix fix = device.tick(T0.plusSeconds(s), Duration.ofSeconds(1)).getFirst();
            GeoPoint truth = DEPOT.offsetMetres(10.0 * s, 0);
            assertThat(truth.distanceTo(new GeoPoint(fix.lat(), fix.lon()))).isBetween(39.5, 120.5);
        }
    }

    private static SimulatedTruck straightNorth(double metres, Duration dwell) {
        return new SimulatedTruck("R-1", "T-1",
                SimulatedRoute.direct(DEPOT, List.of(DEPOT.offsetMetres(metres, 0)), dwell), 10.0);
    }

    /** No GPS noise, no traffic: only the hazards a test is about. */
    private static Conditions conditions(double jumpProbability, double stoppedSpeedNoise, double lossAtStop) {
        return new Conditions(0, jumpProbability, 40, 120, stoppedSpeedNoise, 0, 1, 1, 0, Duration.ZERO, 0,
                0, 0, 0, 0, Duration.ZERO, 0, 0, Duration.ZERO, lossAtStop, 0);
    }
}
