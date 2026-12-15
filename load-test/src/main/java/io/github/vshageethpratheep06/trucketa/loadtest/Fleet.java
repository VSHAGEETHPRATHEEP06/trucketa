package io.github.vshageethpratheep06.trucketa.loadtest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.GeoPoint;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;

/**
 * The trucks of one load test: how they drive and how their devices behave, and where each truck's routes come from.
 *
 * @param runStart          when the test started; part of every route id, so that no two runs share one
 * @param seed              every truck's random numbers derive from it and the truck's number
 * @param uploadEvery       how often a device uploads the fixes it recorded since its last upload
 * @param resendProbability chance, per upload, that the device misses the acknowledgement and sends the same fixes
 *                          again with its next upload
 * @param conditions        what the trucks meet on the road; its own resend probability must be 0, since resends
 *                          happen per upload here
 */
public record Fleet(Instant runStart, long seed, Duration uploadEvery, double resendProbability, Conditions conditions,
                    Traffic traffic, GeoPoint depot, int stopsPerRoute, double stopRadiusM, Duration plannedDwell,
                    double plannedSpeedMps) {

    /** The fleet simulator's depot, in Colombo. */
    public static final GeoPoint DEPOT = new GeoPoint(6.9271, 79.8612);
    public static final ZoneId ZONE = ZoneId.of("Asia/Colombo");

    /**
     * Uploads at most this far apart. With 30 s offline and a resend, an upload then holds under 200 fixes, well
     * within the ingest API's 500 per batch.
     */
    static final Duration MAX_UPLOAD_EVERY = Duration.ofMinutes(1);

    public Fleet {
        if (uploadEvery.compareTo(Duration.ofSeconds(1)) < 0 || uploadEvery.compareTo(MAX_UPLOAD_EVERY) > 0) {
            throw new IllegalArgumentException("uploadEvery must be from 1 s to " + MAX_UPLOAD_EVERY + ": "
                    + uploadEvery);
        }
        if (conditions.resendProbability() != 0) {
            throw new IllegalArgumentException("resends are per upload: set resendProbability, not the conditions'");
        }
    }

    /**
     * The fleet simulator's defaults: realistic hazards, 8 m of GPS noise, signal lost for 30 s at a chance of 0.002
     * a second, city traffic around the depot, six stops within 8 km, two minutes planned at each, 40 km/h planned,
     * and one upload in a hundred sent again.
     */
    public static Fleet standard(Instant runStart, long seed, Duration uploadEvery) {
        Conditions conditions = Conditions.realistic()
                .withGpsNoise(8)
                .withSignalLoss(0.002, Duration.ofSeconds(30))
                .withResends(0);
        return new Fleet(runStart, seed, uploadEvery, 0.01, conditions, Traffic.city(DEPOT, ZONE), DEPOT, 6, 8_000,
                Duration.ofMinutes(2), 40 / 3.6);
    }

    /** Truck {@code number}, from 1, starting its first route at {@code start}. */
    public LoadTruck truck(int number, Instant start) {
        return new LoadTruck(this, number, start);
    }
}
