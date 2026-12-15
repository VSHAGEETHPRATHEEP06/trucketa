package io.github.vshageethpratheep06.trucketa.traveltimes;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.travel.TimeRange;

class StopVisitsTest {

    private static final Instant T = Instant.parse("2026-12-11T03:00:00Z");

    @Test
    void aVisitRunsFromWhenTheTruckStoppedToItsLastStoppedFix() {
        var visits = StopVisits.of(List.of(
                change("R-1", "S1", "APPROACHING", 0),
                change("R-1", "S1", "AT_STOP", 30),
                change("R-2", "S7", "AT_STOP", 40),
                change("R-2", "S7", "DEPARTED", 100),
                change("R-1", "S1", "DEPARTED", 200),
                change("R-1", "S2", "AT_STOP", 500),
                change("R-1", "S2", "DEPARTED", 640)));

        assertThat(visits.get("R-1")).containsExactly(range(30, 200), range(500, 640));
        assertThat(visits.get("R-2")).containsExactly(range(40, 100));
    }

    @Test
    void aTruckStillAtAStopIsThereUntilFurtherNotice() {
        assertThat(StopVisits.of(List.of(change("R-1", "S3", "AT_STOP", 900))).get("R-1"))
                .containsExactly(new TimeRange(T.plusSeconds(900), Instant.MAX));
    }

    @Test
    void aDepartureWithNoArrivalBeforeItIsNoVisit() {
        assertThat(StopVisits.of(List.of(change("R-1", "S1", "DEPARTED", 60)))).isEmpty();
    }

    private static StopVisits.Change change(String route, String stop, String state, long second) {
        return new StopVisits.Change(route, stop, state, T.plusSeconds(second));
    }

    private static TimeRange range(long from, long to) {
        return new TimeRange(T.plusSeconds(from), T.plusSeconds(to));
    }
}
