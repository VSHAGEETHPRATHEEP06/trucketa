package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.travel.TimeRange;
import io.github.vshageethpratheep06.trucketa.travel.TrackPoint;

/**
 * Reads the history service's tables (ADR 0014): a day's fixes, route by route, when trucks were at their stops, and
 * how long each stop took against the plan. The job only reads them; the history service owns them and their
 * migrations.
 */
@Repository
class FixHistory {

    /** Rows fetched at a time: a day is streamed through, never held whole. */
    static final int FETCH_SIZE = 5_000;
    /** How far around the day to look for stop events, for a visit that began or ended outside it. */
    private static final Duration VISIT_MARGIN = Duration.ofDays(1);

    private static final String FIXES = """
            SELECT route_id, device_time, ST_Y(position::geometry) AS lat, ST_X(position::geometry) AS lon
            FROM public.fix
            WHERE device_time >= ? AND device_time < ?
            ORDER BY route_id, device_time""";

    private static final String STOP_CHANGES = """
            SELECT route_id, stop_id, state, event_time
            FROM public.stop_event
            WHERE state IN (?, ?) AND event_time >= ? AND event_time < ?
            ORDER BY event_time""";

    /** Departures, each with the whole time at the stop, whose stop had a planned dwell to compare it with. */
    private static final String DEPARTURES = """
            SELECT dwell_seconds, planned_dwell_seconds
            FROM public.stop_event
            WHERE state = ? AND planned_dwell_seconds > 0 AND event_time >= ? AND event_time < ?""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate readOnly;
    private final TravelTimesProperties properties;

    FixHistory(JdbcTemplate jdbc, PlatformTransactionManager transactions, TravelTimesProperties properties) {
        this.jdbc = jdbc;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        this.properties = properties;
    }

    /** The traversals of every route's fixes from {@code from} to {@code to}, and the stops departed from then. */
    DaySummary summarise(Instant from, Instant to) {
        Map<String, List<TimeRange>> visits = StopVisits.of(stopChanges(from.minus(VISIT_MARGIN),
                to.plus(VISIT_MARGIN)));
        DaySummary summary = new DaySummary(properties.zone());
        Tracks tracks = new Tracks(summary, visits);
        // PostgreSQL streams rows only inside a transaction; otherwise it fetches them all at once.
        readOnly.executeWithoutResult(status -> jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement(FIXES);
            statement.setFetchSize(FETCH_SIZE);
            statement.setObject(1, utc(from));
            statement.setObject(2, utc(to));
            return statement;
        }, tracks));
        tracks.finish();
        jdbc.query(DEPARTURES, row -> {
            summary.addVisit(row.getDouble("dwell_seconds"), row.getInt("planned_dwell_seconds"));
        }, StopState.DEPARTED.name(), utc(from), utc(to));
        return summary;
    }

    private List<StopVisits.Change> stopChanges(Instant from, Instant to) {
        return jdbc.query(STOP_CHANGES, (row, n) -> new StopVisits.Change(row.getString("route_id"),
                        row.getString("stop_id"), row.getString("state"), instant(row, "event_time")),
                StopState.AT_STOP.name(), StopState.DEPARTED.name(), utc(from), utc(to));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }

    /** Collects the rows of one route at a time, in route order, and adds each route's track to the summary. */
    private static final class Tracks implements RowCallbackHandler {

        private final DaySummary summary;
        private final Map<String, List<TimeRange>> visits;
        private String route;
        private List<TrackPoint> track = new ArrayList<>();

        Tracks(DaySummary summary, Map<String, List<TimeRange>> visits) {
            this.summary = summary;
            this.visits = visits;
        }

        @Override
        public void processRow(ResultSet row) throws SQLException {
            String routeId = row.getString("route_id");
            if (!routeId.equals(route)) {
                finish();
                route = routeId;
            }
            Instant time = instant(row, "device_time");
            // The history keeps a fix per pingId, so two can share a device time: the first is taken.
            if (track.isEmpty() || !track.getLast().time().equals(time)) {
                track.add(new TrackPoint(time, row.getDouble("lat"), row.getDouble("lon")));
            }
        }

        void finish() {
            if (route != null) {
                summary.add(track, visits.getOrDefault(route, List.of()));
                route = null;
                track = new ArrayList<>();
            }
        }
    }
}
