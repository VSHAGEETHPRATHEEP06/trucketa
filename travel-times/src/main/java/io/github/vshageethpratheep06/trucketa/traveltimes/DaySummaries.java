package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.sql.Array;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.vshageethpratheep06.trucketa.travel.DwellTotals;
import io.github.vshageethpratheep06.trucketa.travel.PaceHistogram;
import io.github.vshageethpratheep06.trucketa.travel.Tile;

/**
 * The job's own tables, in the {@code travel_times} schema: a summary of each day, and when it was rolled up, with
 * the day's stop visits.
 */
@Repository
class DaySummaries {

    /** When a day was rolled up, and from what. */
    record Rollup(LocalDate day, Instant rolledUpAt, int routes, long fixes, long traversals) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    DaySummaries(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    Map<LocalDate, Rollup> rollups() {
        Map<LocalDate, Rollup> rollups = new HashMap<>();
        jdbc.query("SELECT day, rolled_up_at, routes, fixes, traversals FROM travel_times.rollup", row -> {
            Rollup rollup = new Rollup(row.getObject("day", LocalDate.class),
                    row.getObject("rolled_up_at", OffsetDateTime.class).toInstant(), row.getInt("routes"),
                    row.getLong("fixes"), row.getLong("traversals"));
            rollups.put(rollup.day(), rollup);
        });
        return rollups;
    }

    /** Replaces the summary of {@code day}, all at once. */
    void replace(LocalDate day, DaySummary summary, Instant rolledUpAt) {
        List<Object[]> rows = new ArrayList<>();
        summary.tiles().forEach((tile, hours) -> {
            for (int bucket = 0; bucket < hours.length; bucket++) {
                PaceHistogram histogram = hours[bucket];
                if (histogram.count() > 0) {
                    rows.add(new Object[] {day, tile.id(), bucket, histogram.count(), histogram.seconds(),
                            histogram.metres(), histogram.bins()});
                }
            }
        });
        transactions.executeWithoutResult(status -> {
            // Two runs at once would both roll up the same days: the second waits, then replaces the first's.
            jdbc.execute("SELECT pg_advisory_xact_lock(hashtext('travel_times.rollup'))");
            jdbc.update("DELETE FROM travel_times.tile_day WHERE day = ?", day);
            jdbc.batchUpdate("""
                    INSERT INTO travel_times.tile_day (day, segment_id, bucket, traversals, seconds, metres, bins)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""", rows);
            jdbc.update("""
                    INSERT INTO travel_times.rollup (day, rolled_up_at, routes, fixes, traversals, stop_visits,
                                                     dwell_seconds, planned_dwell_seconds)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (day) DO UPDATE SET rolled_up_at = excluded.rolled_up_at, routes = excluded.routes,
                        fixes = excluded.fixes, traversals = excluded.traversals,
                        stop_visits = excluded.stop_visits, dwell_seconds = excluded.dwell_seconds,
                        planned_dwell_seconds = excluded.planned_dwell_seconds""",
                    day, rolledUpAt.atOffset(ZoneOffset.UTC), summary.routes(), summary.fixes(),
                    summary.traversals(), summary.dwells().visits(), summary.dwells().actualSeconds(),
                    summary.dwells().plannedSeconds());
        });
    }

    /** Every tile's histograms per hour bucket, summed over the days from {@code first} to {@code last}. */
    Map<Tile, PaceHistogram[]> histograms(LocalDate first, LocalDate last) {
        Map<Tile, PaceHistogram[]> tiles = new HashMap<>();
        jdbc.query("""
                SELECT segment_id, bucket, traversals, seconds, metres, bins
                FROM travel_times.tile_day
                WHERE day BETWEEN ? AND ?""", row -> {
            Array bins = row.getArray("bins");
            int[] counts = Arrays.stream((Integer[]) bins.getArray()).mapToInt(Integer::intValue).toArray();
            bins.free();
            tiles.computeIfAbsent(Tile.parse(row.getString("segment_id")), tile -> DaySummary.hours())
                    [row.getInt("bucket")].addAll(PaceHistogram.of(counts, row.getLong("traversals"),
                    row.getDouble("seconds"), row.getDouble("metres")));
        }, first, last);
        return tiles;
    }

    /** The stop visits of the days from {@code first} to {@code last}, added up. */
    DwellTotals dwells(LocalDate first, LocalDate last) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(stop_visits), 0) AS visits, coalesce(sum(dwell_seconds), 0) AS actual,
                       coalesce(sum(planned_dwell_seconds), 0) AS planned
                FROM travel_times.rollup
                WHERE day BETWEEN ? AND ?""", (row, n) -> new DwellTotals(row.getLong("visits"),
                row.getDouble("actual"), row.getDouble("planned")), first, last);
    }

    /** Deletes the summaries of the days before {@code day}, and returns how many days that was. */
    int deleteBefore(LocalDate day) {
        Integer days = transactions.execute(status -> {
            jdbc.update("DELETE FROM travel_times.tile_day WHERE day < ?", day);
            return jdbc.update("DELETE FROM travel_times.rollup WHERE day < ?", day);
        });
        return days == null ? 0 : days;
    }
}
