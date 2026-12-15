package io.github.vshageethpratheep06.trucketa.history;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;

/**
 * The ETAs of every stop still ahead, from {@code route-progress}, in {@code eta_snapshot} (ADR 0017). Progress comes
 * with every fix; only the first progress of each minute of device time is kept per route, which is plenty to
 * calibrate delivery windows on and to score them, at a sixtieth of the rows.
 *
 * <p>Which minute a route last had stored is remembered here, so that the rest of the minute never reaches the
 * database, but only once the batch is committed: a batch that failed is retried in full. The primary key (route,
 * stop, minute) with {@code ON CONFLICT DO NOTHING} keeps the first copy when a batch is delivered again, or after a
 * restart has forgotten which minutes were stored.
 */
@Repository
class EtaHistory {

    private static final String INSERT = """
            INSERT INTO eta_snapshot (route_id, stop_id, minute, plan_version, device_time, eta, history_eta,
                                      window_start, window_end, travel_times_version)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING""";
    private static final String DELETE = "DELETE FROM eta_snapshot WHERE device_time < ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final HistoryProperties properties;
    private final Clock clock;
    /** Per route, the minute of its last stored snapshot, in minutes since the epoch. */
    private final Map<String, Long> storedMinute = new ConcurrentHashMap<>();

    EtaHistory(JdbcTemplate jdbc, TransactionTemplate transaction, HistoryProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.properties = properties;
        this.clock = clock;
    }

    private record Row(RouteProgress progress, StopProgress stop, long minute) {
    }

    /** Stores the ETAs of the first update of each minute per route, in one transaction. */
    void save(List<RouteProgress> updates) {
        LocalDate firstDay = properties.firstDayKept(LocalDate.now(clock));
        Map<String, Long> minutes = new HashMap<>();
        List<String> completed = new ArrayList<>();
        List<Row> rows = new ArrayList<>();
        for (RouteProgress progress : updates) {
            String route = progress.getRouteId();
            if (progress.getStatus() == RouteStatus.COMPLETED) {
                completed.add(route); // no stop is ahead any more
                continue;
            }
            if (FixPartitions.day(progress.getDeviceTime()).isBefore(firstDay)) {
                continue;
            }
            long minute = Math.floorDiv(progress.getDeviceTime().getEpochSecond(), 60);
            Long last = minutes.getOrDefault(route, storedMinute.get(route));
            if (last != null && last >= minute) {
                continue;
            }
            minutes.put(route, minute);
            for (StopProgress stop : progress.getStops()) {
                if (!stop.getPassed() && (stop.getEta() != null || stop.getHistoryEta() != null)) {
                    rows.add(new Row(progress, stop, minute));
                }
            }
        }
        if (!rows.isEmpty()) {
            transaction.executeWithoutResult(status -> jdbc.batchUpdate(INSERT, rows, rows.size(), EtaHistory::bind));
        }
        storedMinute.putAll(minutes);
        completed.forEach(storedMinute::remove);
    }

    /** Deletes the snapshots from before {@code firstDay}; returns how many. */
    int deleteBefore(LocalDate firstDay) {
        return jdbc.update(DELETE, FixHistory.utc(FixPartitions.start(firstDay)));
    }

    /** Forgets the routes with no snapshot since {@code since}, so that routes long over do not pile up. */
    void forgetRoutesQuietSince(Instant since) {
        long minute = Math.floorDiv(since.getEpochSecond(), 60);
        storedMinute.values().removeIf(last -> last < minute);
    }

    private static void bind(PreparedStatement insert, Row row) throws SQLException {
        RouteProgress progress = row.progress();
        StopProgress stop = row.stop();
        insert.setString(1, progress.getRouteId());
        insert.setString(2, stop.getStopId());
        insert.setObject(3, FixHistory.utc(Instant.ofEpochSecond(row.minute() * 60)));
        insert.setInt(4, progress.getPlanVersion());
        insert.setObject(5, FixHistory.utc(progress.getDeviceTime()));
        setTime(insert, 6, stop.getEta());
        setTime(insert, 7, stop.getHistoryEta());
        setTime(insert, 8, stop.getWindowStart());
        setTime(insert, 9, stop.getWindowEnd());
        insert.setString(10, progress.getTravelTimesVersion());
    }

    private static void setTime(PreparedStatement insert, int index, Instant time) throws SQLException {
        if (time == null) {
            insert.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE);
        } else {
            insert.setObject(index, FixHistory.utc(time));
        }
    }
}
