package io.github.vshageethpratheep06.trucketa.loadtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;

class FleetTest {

    private static final Instant START = Instant.parse("2026-12-14T03:00:00Z");

    @Test
    void theStandardFleetHasTheSimulatorsConditionsWithResendsPerUpload() {
        Fleet fleet = Fleet.standard(START, 1, Duration.ofSeconds(5));

        assertThat(fleet.conditions()).isEqualTo(Conditions.realistic().withResends(0));
        assertThat(fleet.resendProbability()).isEqualTo(0.01);
    }

    @Test
    void uploadsAreFromOneSecondToOneMinuteApart() {
        assertThatThrownBy(() -> Fleet.standard(START, 1, Duration.ofMillis(500)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Fleet.standard(START, 1, Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void resendsAreDrawnPerUploadNotByTheDevice() {
        assertThatThrownBy(() -> new Fleet(START, 1, Duration.ofSeconds(5), 0.01, Conditions.realistic(),
                Traffic.none(), Fleet.DEPOT, 6, 8_000, Duration.ofMinutes(2), 11))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
