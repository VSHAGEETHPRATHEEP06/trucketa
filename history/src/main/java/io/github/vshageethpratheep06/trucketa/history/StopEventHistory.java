package io.github.vshageethpratheep06.trucketa.history;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;

/**
 * Every stop-state change from {@code stop-events}, once, in the {@code stop_event} table (ADR 0014). Arrivals
 * are what an ETA is scored against.
 */
@Repository
class StopEventHistory {

    private static final String INSERT = """
            INSERT INTO stop_event (event_id, route_id, truck_id, plan_version, stop_id, sequence, state,
                                    previous_state, event_time, confirmed_time, distance_m, dwell_seconds,
                                    fix_count, max_speed_mps, out_of_sequence, from_backlog, detector,
                                    planned_dwell_seconds)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING""";
    private static final String DELETE = "DELETE FROM stop_event WHERE event_time < ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    StopEventHistory(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /** Stores the events in one transaction; an event already stored (same event id) is left as it is. */
    void save(List<StopEvent> events) {
        if (!events.isEmpty()) {
            transaction.executeWithoutResult(
                    status -> jdbc.batchUpdate(INSERT, events, events.size(), StopEventHistory::bind));
        }
    }

    /** Deletes the events from before {@code firstDay}; returns how many. */
    int deleteBefore(LocalDate firstDay) {
        return jdbc.update(DELETE, FixHistory.utc(FixPartitions.start(firstDay)));
    }

    private static void bind(PreparedStatement insert, StopEvent event) throws SQLException {
        insert.setString(1, event.getEventId());
        insert.setString(2, event.getRouteId());
        insert.setString(3, event.getTruckId());
        insert.setInt(4, event.getPlanVersion());
        insert.setString(5, event.getStopId());
        insert.setInt(6, event.getSequence());
        insert.setString(7, event.getState().name());
        insert.setString(8, event.getPreviousState().name());
        insert.setObject(9, FixHistory.utc(event.getEventTime()));
        insert.setObject(10, FixHistory.utc(event.getConfirmedTime()));
        insert.setDouble(11, event.getDistanceM());
        insert.setDouble(12, event.getDwellSeconds());
        insert.setInt(13, event.getFixCount());
        insert.setDouble(14, event.getMaxSpeedMps());
        insert.setBoolean(15, event.getOutOfSequence());
        insert.setBoolean(16, event.getFromBacklog());
        insert.setString(17, event.getDetector());
        if (event.getPlannedDwellSeconds() == null) {
            insert.setNull(18, Types.INTEGER);
        } else {
            insert.setInt(18, event.getPlannedDwellSeconds());
        }
    }
}
