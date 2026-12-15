package io.github.vshageethpratheep06.trucketa.tracking.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;
import io.github.vshageethpratheep06.trucketa.tracking.topology.TrackingTopics;

/**
 * Topic names, how long a device resend is recognised, how often a failed stream thread may be replaced, and the
 * thresholds of arrival detection. The topics themselves are created outside the apps (docker-compose locally,
 * Terraform in AWS), so the apps need no admin rights on the cluster.
 *
 * @param resendWindow            a copy of a fix received within this time of another copy is a device resend, and
 *                                is dropped (ADR 0013)
 * @param maxThreadReplacements   failed stream threads replaced within {@code threadReplacementWindow} before the
 *                                client shuts down (see {@code ThreadRecovery})
 * @param arrivals                thresholds of arrival detection; see {@link ArrivalTracker.Settings}
 */
@ConfigurationProperties("trucketa.tracking")
public record TrackingProperties(
        @DefaultValue("gps-raw") String gpsRawTopic,
        @DefaultValue("route-plans") String routePlansTopic,
        @DefaultValue("route-positions") String routePositionsTopic,
        @DefaultValue("route-progress") String routeProgressTopic,
        @DefaultValue("stop-events") String stopEventsTopic,
        @DefaultValue("segment-travel-times") String segmentTravelTimesTopic,
        @DefaultValue("PT10M") Duration resendWindow,
        @DefaultValue("10") int maxThreadReplacements,
        @DefaultValue("PT10M") Duration threadReplacementWindow,
        @DefaultValue Arrivals arrivals) {

    public TrackingTopics topics() {
        return new TrackingTopics(gpsRawTopic, routePlansTopic, routePositionsTopic, routeProgressTopic,
                stopEventsTopic, segmentTravelTimesTopic);
    }

    /**
     * {@link ArrivalTracker.Settings} as configuration. The defaults are {@link ArrivalTracker.Settings#defaults()},
     * the settings ArrivalEvaluationTest scores; a test keeps the two equal.
     */
    public record Arrivals(
            @DefaultValue("75") double geofenceM,
            @DefaultValue("500") double approachM,
            @DefaultValue("750") double passedByM,
            @DefaultValue("1.0") double stoppedMps,
            @DefaultValue("3.0") double movingMps,
            @DefaultValue("PT60S") Duration dwell,
            @DefaultValue("PT120S") Duration outOfSequenceDwell,
            @DefaultValue("5") int minFixes,
            @DefaultValue("50") double jumpM,
            @DefaultValue("100") double departM,
            @DefaultValue("2") int departFixes,
            @DefaultValue("PT10S") Duration gap,
            @DefaultValue("PT30S") Duration holdFor,
            @DefaultValue("900") int maxHeld) {

        public ArrivalTracker.Settings settings() {
            return new ArrivalTracker.Settings(geofenceM, approachM, passedByM, stoppedMps, movingMps, dwell,
                    outOfSequenceDwell, minFixes, jumpM, departM, departFixes, gap, holdFor, maxHeld);
        }
    }
}
