package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.travel.EtaErrors;

/**
 * How far the history ETAs of recent days missed (ADR 0017): the ETA snapshots the history service keeps, once a
 * minute per route, each against the truck's first confirmed arrival at that stop. A route id names one route on
 * one day, so a stop's first arrival is the one its ETAs were for. Only ETAs made before the arrival count.
 */
@Repository
class PastEtas {

    /** An ETA made late in the period may be for an arrival after it. */
    private static final Duration ARRIVAL_MARGIN = Duration.ofDays(1);

    // Grouped in the database by horizon bin and whole second of error: a few thousand rows, however many ETAs.
    private static final String SCORES = """
            WITH arrival AS (
                SELECT route_id, stop_id, min(event_time) AS arrived
                FROM public.stop_event
                WHERE state = ? AND event_time >= ? AND event_time < ?
                GROUP BY route_id, stop_id)
            SELECT width_bucket((extract(epoch FROM s.history_eta - s.device_time) / 60)::float8, %s) AS bucket,
                   round(extract(epoch FROM a.arrived - s.history_eta))::bigint AS error_seconds,
                   count(*) AS predictions,
                   count(s.window_start) AS windows,
                   count(*) FILTER (WHERE a.arrived < s.window_start) AS early,
                   count(*) FILTER (WHERE a.arrived > s.window_end) AS late
            FROM public.eta_snapshot s
            JOIN arrival a ON a.route_id = s.route_id AND a.stop_id = s.stop_id
            WHERE s.device_time >= ? AND s.device_time < ? AND s.history_eta IS NOT NULL
              AND s.device_time < a.arrived
            GROUP BY 1, 2""".formatted(Arrays.stream(EtaErrors.HORIZON_MINUTES).mapToObj(Integer::toString)
            .collect(Collectors.joining(",", "ARRAY[", "]::float8[]")));

    /**
     * What the ETAs made in a period came to.
     *
     * @param errors  how far each history ETA missed, by horizon bin
     * @param windows how many of those ETAs had a delivery window
     * @param early   arrivals before their window
     * @param late    arrivals after their window
     */
    record Scores(EtaErrors errors, long windows, long early, long late) {

        double share(long count) {
            return windows == 0 ? Double.NaN : (double) count / windows;
        }
    }

    private final JdbcTemplate jdbc;

    PastEtas(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The history ETAs made from {@code from} to {@code to}, each against the arrival it was for. */
    Scores scores(Instant from, Instant to) {
        EtaErrors errors = new EtaErrors();
        long[] windows = new long[3]; // with a window, early, late
        jdbc.query(SCORES, row -> {
            int bin = Math.max(0, row.getInt("bucket") - 1); // width_bucket counts from 1
            errors.add(bin, row.getLong("error_seconds"), row.getLong("predictions"));
            windows[0] += row.getLong("windows");
            windows[1] += row.getLong("early");
            windows[2] += row.getLong("late");
        }, StopState.AT_STOP.name(), utc(from), utc(to.plus(ARRIVAL_MARGIN)), utc(from), utc(to));
        return new Scores(errors, windows[0], windows[1], windows[2]);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
