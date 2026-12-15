package io.github.vshageethpratheep06.trucketa.travel;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

class HourBucketTest {

    private static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");

    @Test
    void weekdayHoursAreTheFirst24BucketsAndWeekendHoursTheNext24InLocalTime() {
        // Colombo is 5:30 ahead of UTC. 2026-03-09 is a Monday.
        assertThat(HourBucket.of(Instant.parse("2026-03-09T03:00:00Z"), COLOMBO)).as("Monday 08:30").isEqualTo(8);
        assertThat(HourBucket.of(Instant.parse("2026-03-13T12:00:00Z"), COLOMBO)).as("Friday 17:30").isEqualTo(17);
        assertThat(HourBucket.of(Instant.parse("2026-03-13T20:00:00Z"), COLOMBO)).as("Saturday 01:30").isEqualTo(25);
        assertThat(HourBucket.of(Instant.parse("2026-03-15T18:00:00Z"), COLOMBO)).as("Sunday 23:30").isEqualTo(47);
        assertThat(HourBucket.of(Instant.parse("2026-03-15T18:30:00Z"), COLOMBO)).as("Monday 00:00").isEqualTo(0);
    }

    @Test
    void aBucketKnowsItsHourAndKindOfDay() {
        assertThat(HourBucket.label(8)).isEqualTo("weekday 08:00");
        assertThat(HourBucket.label(32)).isEqualTo("weekend 08:00");
        assertThat(HourBucket.isWeekend(23)).isFalse();
        assertThat(HourBucket.isWeekend(24)).isTrue();
        assertThat(HourBucket.hour(47)).isEqualTo(23);
    }
}
