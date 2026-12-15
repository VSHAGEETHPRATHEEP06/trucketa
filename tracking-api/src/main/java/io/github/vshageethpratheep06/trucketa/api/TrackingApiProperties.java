package io.github.vshageethpratheep06.trucketa.api;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param retention how long a route's state stays in Redis after its last update
 * @param sseTimeout how long an SSE connection stays open; browsers reconnect on their own after it
 */
@ConfigurationProperties("trucketa.tracking-api")
public record TrackingApiProperties(
        @DefaultValue("route-plans") String plansTopic,
        @DefaultValue("route-progress") String progressTopic,
        @DefaultValue("stop-events") String stopEventsTopic,
        @DefaultValue("notifications") String notificationsTopic,
        @DefaultValue("PT36H") Duration retention,
        @DefaultValue("PT30M") Duration sseTimeout) {
}
