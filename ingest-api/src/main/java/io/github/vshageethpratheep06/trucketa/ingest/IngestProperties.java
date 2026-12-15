package io.github.vshageethpratheep06.trucketa.ingest;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param pingsTopic    topic that receives every accepted fix
 * @param plansTopic    compacted topic that holds the current plan of every route
 * @param maxClockSkew  how far in the future a device time may be before the fix is rejected;
 *                      a device with a bad clock would otherwise pin a route's event time ahead of reality
 * @param sendTimeout   how long a request waits for Kafka to acknowledge the whole batch
 */
@ConfigurationProperties("trucketa.ingest")
public record IngestProperties(
        @DefaultValue("gps-raw") String pingsTopic,
        @DefaultValue("route-plans") String plansTopic,
        @DefaultValue("PT2M") Duration maxClockSkew,
        @DefaultValue("PT10S") Duration sendTimeout) {
}
