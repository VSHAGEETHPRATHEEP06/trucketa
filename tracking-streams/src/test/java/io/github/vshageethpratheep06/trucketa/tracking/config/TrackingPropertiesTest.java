package io.github.vshageethpratheep06.trucketa.tracking.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;
import io.github.vshageethpratheep06.trucketa.tracking.topology.TrackingTopics;

class TrackingPropertiesTest {

    @Test
    void withNothingConfiguredArrivalDetectionRunsWithTheSettingsTheEvaluationScored() {
        TrackingProperties properties = bind(Map.of());

        assertThat(properties.arrivals().settings()).isEqualTo(ArrivalTracker.Settings.defaults());
        assertThat(properties.topics()).isEqualTo(TrackingTopics.defaults());
    }

    @Test
    void aThresholdCanBeChangedInConfiguration() {
        TrackingProperties properties = bind(Map.of(
                "trucketa.tracking.arrivals.dwell", "PT90S",
                "trucketa.tracking.arrivals.geofence-m", "60"));

        assertThat(properties.arrivals().settings().dwell()).hasSeconds(90);
        assertThat(properties.arrivals().settings().geofenceM()).isEqualTo(60.0);
    }

    @Test
    void aResendIsRecognisedForTenMinutesUnlessConfiguredOtherwise() {
        assertThat(bind(Map.of()).resendWindow()).isEqualTo(Duration.ofMinutes(10));
        assertThat(bind(Map.of("trucketa.tracking.resend-window", "PT30M")).resendWindow())
                .isEqualTo(Duration.ofMinutes(30));
    }

    private static TrackingProperties bind(Map<String, String> configuration) {
        return new Binder(new MapConfigurationPropertySource(configuration))
                .bindOrCreate("trucketa.tracking", TrackingProperties.class);
    }
}
