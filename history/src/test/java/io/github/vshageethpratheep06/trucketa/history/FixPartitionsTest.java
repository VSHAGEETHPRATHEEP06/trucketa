package io.github.vshageethpratheep06.trucketa.history;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;

class FixPartitionsTest {

    @Test
    void aFixBelongsToTheUtcDayOfItsDeviceTime() {
        assertThat(FixPartitions.day(Instant.parse("2026-12-12T23:59:59.999Z"))).isEqualTo("2026-12-12");
        assertThat(FixPartitions.day(Instant.parse("2026-12-13T00:00:00Z"))).isEqualTo("2026-12-13");
        assertThat(FixPartitions.day(OffsetDateTime.parse("2026-12-13T05:00:00+05:30").toInstant()))
                .as("05:00 in Colombo is still the day before in UTC")
                .isEqualTo("2026-12-12");
    }

    @Test
    void aPartitionIsNamedAfterItsDayAndTheNameGivesTheDayBack() {
        LocalDate day = LocalDate.of(2026, 12, 12);

        assertThat(FixPartitions.name(day)).isEqualTo("fix_p20261212");
        assertThat(FixPartitions.dayOf("fix_p20261212")).hasValue(day);
        assertThat(FixPartitions.dayOf("fix")).isEmpty();
        assertThat(FixPartitions.dayOf("fix_p2026121")).isEmpty();
        assertThat(FixPartitions.dayOf("fix_p20261212_old")).isEmpty();
    }

    @Test
    void aPartitionHoldsOneUtcDayIncludingItsStartAndExcludingTheNextDaysStart() {
        assertThat(FixPartitions.create(LocalDate.of(2026, 12, 31))).isEqualTo(
                "CREATE TABLE IF NOT EXISTS fix_p20261231 PARTITION OF fix"
                        + " FOR VALUES FROM ('2026-12-31T00:00:00Z') TO ('2027-01-01T00:00:00Z')");
        assertThat(FixPartitions.drop(LocalDate.of(2026, 12, 31))).isEqualTo("DROP TABLE IF EXISTS fix_p20261231");
    }
}
