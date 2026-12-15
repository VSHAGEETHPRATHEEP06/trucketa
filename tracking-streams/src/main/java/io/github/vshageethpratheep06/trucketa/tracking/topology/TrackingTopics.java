package io.github.vshageethpratheep06.trucketa.tracking.topology;

/**
 * Topic names used by the tracking topology. All but segment travel times are keyed by routeId and co-partitioned;
 * those are keyed by map tile, and read whole by every instance.
 */
public record TrackingTopics(String gpsRaw, String routePlans, String routePositions, String routeProgress,
                             String stopEvents, String segmentTravelTimes) {

    public static TrackingTopics defaults() {
        return new TrackingTopics("gps-raw", "route-plans", "route-positions", "route-progress", "stop-events",
                "segment-travel-times");
    }
}
