package io.github.vshageethpratheep06.trucketa.simulator;

import java.net.URI;
import java.time.Duration;
import java.time.ZoneId;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.GeoPoint;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;

/**
 * @param signalLossProbability chance, per truck per tick, that the device loses signal
 * @param signalLossDuration    how long it stays offline; its fixes are uploaded late, after its next live fix
 * @param resendProbability     chance, per upload, that the device misses the acknowledgement and sends the same
 *                              fixes again with its next upload; tracking-streams drops the copies
 * @param hazards               red lights, customers driven past, GPS jumps, parking off the geocode, swapped
 *                              stops and signal loss at stops, at the rates of {@link Conditions#realistic()};
 *                              false leaves only GPS noise, signal loss on the road, and resends
 * @param traffic               congestion as in {@link Traffic#city}, centred on the depot: trucks slow down near it,
 *                              more in weekday rush hours. What travel-time history learns (ADR 0015).
 * @param zone                  local time, for the rush hours
 * @param seed                  fixed seed for a repeatable run; 0 picks a random one
 * @param duration              stop after this long; 0 runs until stopped
 */
@ConfigurationProperties("trucketa.simulator")
public record SimulatorProperties(
        @DefaultValue("http://localhost:8085") URI ingestUrl,
        @DefaultValue("20") int trucks,
        @DefaultValue("6") int stopsPerRoute,
        @DefaultValue("8") double stopRadiusKm,
        @DefaultValue("40") double speedKmh,
        @DefaultValue("PT2M") Duration dwell,
        @DefaultValue("PT1S") Duration pingInterval,
        @DefaultValue("8") double gpsNoiseMetres,
        @DefaultValue("0.002") double signalLossProbability,
        @DefaultValue("PT30S") Duration signalLossDuration,
        @DefaultValue("0.01") double resendProbability,
        @DefaultValue("true") boolean hazards,
        @DefaultValue("true") boolean traffic,
        @DefaultValue("Asia/Colombo") ZoneId zone,
        @DefaultValue("6.9271") double depotLat,
        @DefaultValue("79.8612") double depotLon,
        @DefaultValue("0") long seed,
        @DefaultValue("PT0S") Duration duration) {

    /** The congestion every truck drives in. */
    public Traffic cityTraffic() {
        return traffic ? Traffic.city(new GeoPoint(depotLat, depotLon), zone) : Traffic.none();
    }

    /** What the simulated trucks and devices meet on the road. */
    public Conditions conditions() {
        Conditions base = hazards ? Conditions.realistic() : Conditions.clean(gpsNoiseMetres);
        return base.withGpsNoise(gpsNoiseMetres)
                .withSignalLoss(signalLossProbability, signalLossDuration)
                .withResends(resendProbability);
    }
}
