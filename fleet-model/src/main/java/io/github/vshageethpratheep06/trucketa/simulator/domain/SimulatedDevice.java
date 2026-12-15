package io.github.vshageethpratheep06.trucketa.simulator.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * The GPS unit in a truck, under the given {@link Conditions}. It adds position noise and the occasional
 * multipath jump, reports a little speed while standing still, and sometimes loses signal: on the road, or
 * while parked at a stop until shortly after the truck leaves. While offline it keeps its fixes; when the signal
 * returns it sends the live fix first and the backlog after it, so the backlog reaches the platform out of order,
 * as it does from real devices. Now and then it misses the acknowledgement of an upload, and sends the same fixes
 * again after its next live fix.
 */
public final class SimulatedDevice {

    /** A fix as the device reports it. */
    public record Fix(String pingId, String routeId, String truckId, Instant deviceTime,
                      double lat, double lon, double speedMps, double headingDeg, double accuracyM) {
    }

    private final SimulatedTruck truck;
    private final Conditions conditions;
    private final Random random;
    private final List<Fix> backlog = new ArrayList<>();
    private Instant offlineUntil;
    private int lastStop = -1;
    private Instant losesSignalAtStopAt;
    private boolean offlineAtStop;
    private List<Fix> unacknowledged = List.of();

    public SimulatedDevice(SimulatedTruck truck, Conditions conditions, Random random) {
        this.truck = truck;
        this.conditions = conditions;
        this.random = random;
    }

    /**
     * Advances the truck and returns the fixes the device uploads at {@code now}: none, one, or a backlog; and
     * after them, the previous upload again if its acknowledgement was lost.
     */
    public List<Fix> tick(Instant now, Duration elapsed) {
        List<Fix> upload = newFixes(now, elapsed);
        if (upload.isEmpty()) {
            return upload; // offline: an unacknowledged upload waits for the next one
        }
        if (!unacknowledged.isEmpty()) {
            upload = new ArrayList<>(upload);
            upload.addAll(unacknowledged);
        }
        unacknowledged = chance(conditions.resendProbability()) ? List.copyOf(upload) : List.of();
        return upload;
    }

    /** The fixes the device has to send at {@code now}: none while offline, else the live fix and any backlog. */
    private List<Fix> newFixes(Instant now, Duration elapsed) {
        SimulatedTruck.State state = truck.advance(now, elapsed);
        signalLossAtStop(state, now);
        Fix live = measure(state);

        if (offlineAtStop || (offlineUntil != null && now.isBefore(offlineUntil))) {
            backlog.add(live);
            return List.of();
        }
        if (!backlog.isEmpty()) {
            List<Fix> upload = new ArrayList<>(backlog.size() + 1);
            upload.add(live);
            upload.addAll(backlog);
            backlog.clear();
            return upload;
        }
        if (chance(conditions.signalLossProbability())) {
            offlineUntil = now.plus(conditions.signalLossDuration());
            backlog.add(live);
            return List.of();
        }
        return List.of(live);
    }

    /** Whether the device is holding fixes it has not been able to send. */
    public boolean isOffline() {
        return offlineAtStop || !backlog.isEmpty();
    }

    public SimulatedTruck truck() {
        return truck;
    }

    /**
     * Soon after the truck parks, the device may lose signal (a loading bay); it gets it back 10 to 30 s after the
     * truck leaves, so the whole stop reaches the platform as a late backlog.
     */
    private void signalLossAtStop(SimulatedTruck.State state, Instant now) {
        int stop = state.atStop();
        if (stop >= 0 && stop != lastStop && chance(conditions.signalLossAtStopProbability())) {
            losesSignalAtStopAt = now.plusSeconds(3 + random.nextInt(13));
        }
        if (stop < 0) {
            losesSignalAtStopAt = null;
        }
        if (losesSignalAtStopAt != null && !now.isBefore(losesSignalAtStopAt)) {
            offlineAtStop = true;
            losesSignalAtStopAt = null;
        }
        if (offlineAtStop && stop < 0) {
            offlineAtStop = false;
            offlineUntil = now.plusSeconds(10 + random.nextInt(21));
        }
        lastStop = stop;
    }

    private Fix measure(SimulatedTruck.State state) {
        double north = random.nextGaussian() * conditions.gpsNoiseM();
        double east = random.nextGaussian() * conditions.gpsNoiseM();
        if (chance(conditions.jumpProbability())) {
            double jump = conditions.jumpMinM() + random.nextDouble() * (conditions.jumpMaxM() - conditions.jumpMinM());
            double bearing = random.nextDouble() * 2 * Math.PI;
            north += jump * Math.cos(bearing);
            east += jump * Math.sin(bearing);
        }
        GeoPoint noisy = state.position().offsetMetres(north, east);
        // Doppler speed stays accurate when the position jumps; standing still, it still reads a little above zero.
        double speed = state.speedMps() > 0
                ? Math.max(0, state.speedMps() * (1 + random.nextGaussian() * 0.03))
                : Math.abs(random.nextGaussian() * conditions.stoppedSpeedNoiseMps());
        double accuracy = conditions.gpsNoiseM() * (1 + random.nextDouble());
        return new Fix(UUID.randomUUID().toString(), truck.routeId(), truck.truckId(), state.time(),
                noisy.lat(), noisy.lon(), speed, state.headingDeg(), accuracy);
    }

    private boolean chance(double probability) {
        return probability > 0 && random.nextDouble() < probability;
    }
}
