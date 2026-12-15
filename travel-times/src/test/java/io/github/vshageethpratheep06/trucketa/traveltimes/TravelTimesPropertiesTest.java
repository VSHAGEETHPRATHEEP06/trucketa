package io.github.vshageethpratheep06.trucketa.traveltimes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;

class TravelTimesPropertiesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 12);

    @Test
    void withNothingConfiguredAModelIsBuiltFromTheFourWeeksBeforeToday() {
        TravelTimesProperties properties = bind(Map.of());

        assertThat(properties.days(TODAY)).hasSize(28)
                .startsWith(LocalDate.of(2026, 11, 14)).endsWith(LocalDate.of(2026, 12, 11));
        assertThat(properties.firstDayKept(TODAY)).isEqualTo("2026-10-17");
        assertThat(properties.topic()).isEqualTo("segment-travel-times");
        assertThat(properties.zone()).isEqualTo(ZoneId.of("Asia/Colombo"));
        assertThat(properties.minSamples()).isEqualTo(TravelTimeModel.MIN_SAMPLES);
    }

    @Test
    void todayIsInOnlyWhenAskedFor() {
        assertThat(bind(Map.of("trucketa.travel-times.include-today", "true")).days(TODAY)).hasSize(29)
                .endsWith(TODAY);
    }

    @Test
    void aDayIsSettledThreeHoursAfterItEndsInLocalTime() {
        TravelTimesProperties properties = bind(Map.of());
        LocalDate yesterday = TODAY.minusDays(1);

        assertThat(properties.end(yesterday)).as("midnight in Colombo").isEqualTo("2026-12-11T18:30:00Z");
        assertThat(properties.settled(yesterday, Instant.parse("2026-12-11T21:29:59Z"))).isFalse();
        assertThat(properties.settled(yesterday, Instant.parse("2026-12-11T21:30:00Z"))).isTrue();
    }

    @Test
    void summariesAreKeptAtLeastAsLongAsTheWindow() {
        assertThatThrownBy(() -> bind(Map.of("trucketa.travel-times.keep", "P14D")))
                .rootCause().hasMessageContaining("at least as long as the window");
        assertThatThrownBy(() -> bind(Map.of("trucketa.travel-times.window", "P0D")))
                .rootCause().hasMessageContaining("at least a day");
    }

    @Test
    void windowsAreCalibratedOnTheWeekBeforeTodayToHoldNineInTenArrivals() {
        TravelTimesProperties properties = bind(Map.of());

        assertThat(properties.calibrationDays(TODAY)).hasSize(7).endsWith(TODAY.minusDays(1));
        assertThat(properties.coverage()).isEqualTo(0.9);
        assertThat(properties.minPredictions()).isEqualTo(200);
        assertThat(bind(Map.of("trucketa.travel-times.include-today", "true")).calibrationDays(TODAY))
                .hasSize(8).endsWith(TODAY);
        assertThatThrownBy(() -> bind(Map.of("trucketa.travel-times.coverage", "1")))
                .rootCause().hasMessageContaining("between 0 and 1");
        assertThatThrownBy(() -> bind(Map.of("trucketa.travel-times.min-predictions", "18")))
                .rootCause().hasMessageContaining("at least 19");
    }

    private static TravelTimesProperties bind(Map<String, String> configuration) {
        return new Binder(new MapConfigurationPropertySource(configuration))
                .bindOrCreate("trucketa.travel-times", TravelTimesProperties.class);
    }
}
