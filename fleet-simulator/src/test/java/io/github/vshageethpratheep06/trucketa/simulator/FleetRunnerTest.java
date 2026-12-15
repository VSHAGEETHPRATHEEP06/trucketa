package io.github.vshageethpratheep06.trucketa.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class FleetRunnerTest {

    @Test
    void aSecondRunOnTheSameDayGivesItsRoutesNewIds() {
        LocalDate day = LocalDate.of(2026, 12, 12);

        String morning = FleetRunner.routeId(day, Instant.parse("2026-12-12T07:45:10Z"), 2, 1);
        String evening = FleetRunner.routeId(day, Instant.parse("2026-12-12T18:53:49Z"), 2, 1);

        assertThat(morning).isEqualTo("R-20261212-074510-002-1");
        assertThat(evening).isEqualTo("R-20261212-185349-002-1");
    }
}
