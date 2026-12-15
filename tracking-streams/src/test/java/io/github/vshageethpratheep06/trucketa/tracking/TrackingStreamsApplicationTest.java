package io.github.vshageethpratheep06.trucketa.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;

/** The application context wires up without a broker: Streams is built but not started. */
@SpringBootTest(properties = {
        "spring.kafka.streams.auto-startup=false",
        "spring.kafka.streams.properties.schema.registry.url=mock://context-test"})
class TrackingStreamsApplicationTest {

    @Autowired
    @Qualifier("kafkaStreamsHealthIndicator")
    HealthIndicator streamsHealth;

    @Test
    void healthIsDownUntilStreamsRuns() {
        assertThat(streamsHealth.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(streamsHealth.health().getDetails()).containsEntry("state", "NOT_STARTED");
    }
}
