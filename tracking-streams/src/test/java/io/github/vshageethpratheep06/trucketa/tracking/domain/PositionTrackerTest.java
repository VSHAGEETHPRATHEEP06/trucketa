package io.github.vshageethpratheep06.trucketa.tracking.domain;

import static io.github.vshageethpratheep06.trucketa.tracking.Pings.T0;
import static io.github.vshageethpratheep06.trucketa.tracking.Pings.ping;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;

class PositionTrackerTest {

    @Test
    void theFirstFixStartsTheRoute() {
        RoutePosition position = PositionTracker.apply(null, ping("p1", "R-1", T0, 6.90, 79.85));

        assertThat(position.getLat()).isEqualTo(6.90);
        assertThat(position.getDeviceTime()).isEqualTo(T0);
        assertThat(position.getPingCount()).isEqualTo(1);
        assertThat(position.getOutOfOrderCount()).isZero();
    }

    @Test
    void aNewerFixMovesTheTruck() {
        RoutePosition start = PositionTracker.apply(null, ping("p1", "R-1", T0, 6.90, 79.85));

        RoutePosition next = PositionTracker.apply(start, ping("p2", "R-1", T0.plusSeconds(10), 6.91, 79.86));

        assertThat(next.getLat()).isEqualTo(6.91);
        assertThat(next.getLastPingId()).isEqualTo("p2");
        assertThat(next.getPingCount()).isEqualTo(2);
    }

    @Test
    void aPositionKeepsWhenTheIngestApiReceivedItsFix() {
        var newest = ping("p2", "R-1", T0.plusSeconds(10), 6.91, 79.86);
        RoutePosition first = PositionTracker.apply(null, ping("p1", "R-1", T0, 6.90, 79.85));

        RoutePosition moved = PositionTracker.apply(first, newest);
        RoutePosition afterALateFix = PositionTracker.apply(moved, ping("p0", "R-1", T0.minusSeconds(5), 6.89, 79.84));

        assertThat(first.getReceivedTime()).isEqualTo(T0.plusMillis(300));
        assertThat(moved.getReceivedTime()).isEqualTo(newest.getReceivedTime());
        assertThat(afterALateFix.getReceivedTime()).isEqualTo(newest.getReceivedTime()); // the fix it still shows
    }

    @Test
    void anOlderFixIsCountedButDoesNotMoveTheTruckBackwards() {
        RoutePosition current = PositionTracker.apply(null, ping("p2", "R-1", T0.plusSeconds(10), 6.91, 79.86));

        RoutePosition after = PositionTracker.apply(current, ping("p1", "R-1", T0, 6.90, 79.85));

        assertThat(after.getLat()).isEqualTo(6.91);
        assertThat(after.getDeviceTime()).isEqualTo(T0.plusSeconds(10));
        assertThat(after.getPingCount()).isEqualTo(2);
        assertThat(after.getOutOfOrderCount()).isEqualTo(1);
    }

    @Test
    void aCopyOfTheNewestFixIsCountedButChangesNothingElse() {
        // Resends are dropped before this (ResendFilter); this is a copy that came later than the resend window.
        var fix = ping("p1", "R-1", T0, 6.90, 79.85);
        RoutePosition current = PositionTracker.apply(null, fix);

        RoutePosition after = PositionTracker.apply(current, fix);

        assertThat(after.getDeviceTime()).isEqualTo(T0);
        assertThat(after.getLat()).isEqualTo(6.90);
        assertThat(after.getPingCount()).isEqualTo(2);
        assertThat(after.getOutOfOrderCount()).isEqualTo(1);
    }
}
