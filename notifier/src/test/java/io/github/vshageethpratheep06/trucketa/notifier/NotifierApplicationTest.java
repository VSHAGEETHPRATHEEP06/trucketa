package io.github.vshageethpratheep06.trucketa.notifier;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;

import io.github.vshageethpratheep06.trucketa.notification.Notifier;
import io.github.vshageethpratheep06.trucketa.notifier.config.NotifierProperties;

/** The application context wires up without a broker: Streams is built but not started. */
@SpringBootTest(properties = {
        "spring.kafka.streams.auto-startup=false",
        "spring.kafka.streams.properties.schema.registry.url=mock://context-test"})
class NotifierApplicationTest {

    @Autowired
    @Qualifier("kafkaStreamsHealthIndicator")
    HealthIndicator streamsHealth;

    @Autowired
    NotifierProperties properties;

    @Test
    void healthIsDownUntilStreamsRuns() {
        assertThat(streamsHealth.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(streamsHealth.health().getDetails()).containsEntry("state", "NOT_STARTED");
    }

    @Test
    void theSettingsFileTellsWhatTheEvaluationScored() {
        assertThat(properties.settings()).isEqualTo(Notifier.Settings.defaults());
    }
}
