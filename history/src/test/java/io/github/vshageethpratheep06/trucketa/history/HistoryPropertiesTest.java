package io.github.vshageethpratheep06.trucketa.history;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.Period;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class HistoryPropertiesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 12);

    @Test
    void withNothingConfiguredTodayAndTheFourteenDaysBeforeItAreKept() {
        HistoryProperties properties = bind(Map.of());

        assertThat(properties.retention()).isEqualTo(Period.ofDays(14));
        assertThat(properties.firstDayKept(TODAY)).isEqualTo("2026-11-28");
        assertThat(properties.fixesTopic()).isEqualTo("gps-raw");
        assertThat(properties.stopEventsTopic()).isEqualTo("stop-events");
    }

    @Test
    void retentionCanBeConfiguredInDays() {
        assertThat(bind(Map.of("trucketa.history.retention", "30d")).firstDayKept(TODAY)).isEqualTo("2026-11-12");
        assertThat(bind(Map.of("trucketa.history.retention", "P0D")).firstDayKept(TODAY))
                .as("today only").isEqualTo(TODAY);
    }

    private static HistoryProperties bind(Map<String, String> configuration) {
        return new Binder(new MapConfigurationPropertySource(configuration))
                .bindOrCreate("trucketa.history", HistoryProperties.class);
    }
}
