package io.github.vshageethpratheep06.trucketa.simulator.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

class TrafficTest {

    private static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");
    private static final GeoPoint CENTRE = new GeoPoint(6.9271, 79.8612);
    private static final Traffic TRAFFIC = Traffic.city(CENTRE, COLOMBO);

    @Test
    void atTheCentreTrucksLoseAThirdOfTheirSpeedAndMoreThanHalfInAWeekdayRushHour() {
        assertThat(TRAFFIC.speedFactor(CENTRE, local("2026-12-11T08:00"))).as("Friday 08:00").isCloseTo(0.4, within(1e-9));
        assertThat(TRAFFIC.speedFactor(CENTRE, local("2026-12-11T12:00"))).as("Friday noon").isCloseTo(0.7, within(1e-9));
        assertThat(TRAFFIC.speedFactor(CENTRE, local("2026-12-12T08:00"))).as("Saturday 08:00").isCloseTo(0.7, within(1e-9));
    }

    @Test
    void theSlowdownEasesOffLinearlyToNothingFiveKilometresOut() {
        Instant rush = local("2026-12-11T17:00");

        assertThat(TRAFFIC.speedFactor(CENTRE.offsetMetres(2500, 0), rush)).isCloseTo(0.7, within(1e-3));
        assertThat(TRAFFIC.speedFactor(CENTRE.offsetMetres(0, 5010), rush)).isEqualTo(1.0);
        assertThat(TRAFFIC.speedFactor(CENTRE.offsetMetres(-8000, 0), rush)).isEqualTo(1.0);
    }

    @Test
    void rushHoursAreSevenToHalfPastNineAndHalfPastFourToSevenLocalTime() {
        assertThat(TRAFFIC.isRushHour(local("2026-12-11T06:59"))).isFalse();
        assertThat(TRAFFIC.isRushHour(local("2026-12-11T07:00"))).isTrue();
        assertThat(TRAFFIC.isRushHour(local("2026-12-11T09:29"))).isTrue();
        assertThat(TRAFFIC.isRushHour(local("2026-12-11T09:30"))).isFalse();
        assertThat(TRAFFIC.isRushHour(local("2026-12-11T16:30"))).isTrue();
        assertThat(TRAFFIC.isRushHour(local("2026-12-11T18:59"))).isTrue();
        assertThat(TRAFFIC.isRushHour(local("2026-12-11T19:00"))).isFalse();
        assertThat(TRAFFIC.isRushHour(Instant.parse("2026-12-11T02:30:00Z"))).as("08:00 in Colombo").isTrue();
    }

    @Test
    void withoutTrafficEveryTruckDrivesAtItsOwnSpeed() {
        assertThat(Traffic.none().speedFactor(CENTRE, local("2026-12-11T08:00"))).isEqualTo(1.0);
    }

    private static Instant local(String dateTime) {
        return LocalDateTime.parse(dateTime).atZone(COLOMBO).toInstant();
    }
}
