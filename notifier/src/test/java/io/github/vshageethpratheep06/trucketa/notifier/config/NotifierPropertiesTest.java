package io.github.vshageethpratheep06.trucketa.notifier.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import io.github.vshageethpratheep06.trucketa.notification.Notifier;
import io.github.vshageethpratheep06.trucketa.notifier.topology.NotifierTopics;

class NotifierPropertiesTest {

    @Test
    void withNothingConfiguredTheNotifierRunsWithTheSettingsTheEvaluationScored() {
        NotifierProperties properties = bind(Map.of());

        assertThat(properties.settings()).isEqualTo(Notifier.Settings.defaults());
        assertThat(properties.topics()).isEqualTo(NotifierTopics.defaults());
        assertThat(properties.retention()).isEqualTo(Duration.ofHours(36));
        assertThat(properties.firstStartLookback()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void aSettingCanBeChangedInConfiguration() {
        NotifierProperties properties = bind(Map.of(
                "trucketa.notifier.tolerance", "PT10M",
                "trucketa.notifier.min-interval", "PT15M"));

        assertThat(properties.settings().tolerance()).isEqualTo(Duration.ofMinutes(10));
        assertThat(properties.settings().minInterval()).isEqualTo(Duration.ofMinutes(15));
        assertThat(properties.settings().roundTo()).isEqualTo(Duration.ofMinutes(1));
    }

    private static NotifierProperties bind(Map<String, String> configuration) {
        return new Binder(new MapConfigurationPropertySource(configuration))
                .bindOrCreate("trucketa.notifier", NotifierProperties.class);
    }
}
