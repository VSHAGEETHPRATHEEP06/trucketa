package io.github.vshageethpratheep06.trucketa.history;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Every fix from {@code gps-raw}, once, in the {@code fix} table: one partition per UTC day of device time
 * (ADR 0014). A day's partition is created when its first fix arrives and dropped once the day is past retention.
 */
@Repository
class FixHistory {

    // ST_MakePoint takes x, y: longitude first. A device resend is the same row (truck, pingId, device time).
    private static final String INSERT = """
            INSERT INTO fix (device_time, truck_id, ping_id, route_id, received_time, position,
                             speed_mps, heading_deg, accuracy_m)
            VALUES (?, ?, ?, ?, ?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?, ?, ?)
            ON CONFLICT DO NOTHING""";
    private static final String PARTITIONS = """
            SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
            WHERE i.inhparent = 'fix'::regclass""";
    // Creating or dropping a partition locks the whole fix table. If a long read holds that lock up, inserts would
    // queue behind the waiting DDL: it gives up after a few seconds instead, and is tried again later.
    private static final String LOCK_TIMEOUT = "SET LOCAL lock_timeout = '5s'";
    // Instances create and drop partitions one at a time, so CREATE ... IF NOT EXISTS cannot race.
    private static final String LOCK = "SELECT pg_advisory_xact_lock(hashtext('fix-partitions'))";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final HistoryProperties properties;
    private final Clock clock;
    private final Counter tooOld;
    /** Days whose partition this instance has created, or found already there. */
    private final Set<LocalDate> partitions = ConcurrentHashMap.newKeySet();

    FixHistory(JdbcTemplate jdbc, TransactionTemplate transaction, HistoryProperties properties, Clock clock,
               MeterRegistry meters) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.properties = properties;
        this.clock = clock;
        this.tooOld = Counter.builder("trucketa.history.fixes.too.old")
                .description("Fixes not stored because their device time is before the retention period")
                .register(meters);
    }

    /**
     * Stores the fixes in one transaction; a fix already stored is left as it is. A fix from before the retention
     * period is counted, not stored.
     */
    void save(List<GpsPing> fixes) {
        LocalDate firstDay = properties.firstDayKept(LocalDate.now(clock));
        List<GpsPing> kept = fixes.stream()
                .filter(fix -> !FixPartitions.day(fix.getDeviceTime()).isBefore(firstDay))
                .toList();
        tooOld.increment(fixes.size() - kept.size());
        if (kept.isEmpty()) {
            return;
        }
        try {
            kept.stream().map(fix -> FixPartitions.day(fix.getDeviceTime())).distinct()
                    .filter(day -> !partitions.contains(day))
                    .forEach(this::createPartition);
            transaction.executeWithoutResult(status -> jdbc.batchUpdate(INSERT, kept, kept.size(), FixHistory::bind));
        } catch (DataAccessException e) {
            partitions.clear(); // another instance may have dropped one: check them all again on the retry
            throw e;
        }
    }

    /** Drops the partitions of the days before {@code firstDay}, oldest first; returns those days. */
    List<LocalDate> dropDaysBefore(LocalDate firstDay) {
        List<LocalDate> days = jdbc.queryForList(PARTITIONS, String.class).stream()
                .map(FixPartitions::dayOf)
                .flatMap(Optional::stream)
                .filter(day -> day.isBefore(firstDay))
                .sorted()
                .toList();
        for (LocalDate day : days) {
            changePartitions(FixPartitions.drop(day));
            partitions.remove(day);
        }
        return days;
    }

    private void createPartition(LocalDate day) {
        changePartitions(FixPartitions.create(day));
        partitions.add(day);
    }

    private void changePartitions(String ddl) {
        transaction.executeWithoutResult(status -> {
            jdbc.execute(LOCK_TIMEOUT);
            jdbc.execute(LOCK);
            jdbc.execute(ddl);
        });
    }

    private static void bind(PreparedStatement insert, GpsPing fix) throws SQLException {
        insert.setObject(1, utc(fix.getDeviceTime()));
        insert.setString(2, fix.getTruckId());
        insert.setString(3, fix.getPingId());
        insert.setString(4, fix.getRouteId());
        insert.setObject(5, utc(fix.getReceivedTime()));
        insert.setDouble(6, fix.getLon());
        insert.setDouble(7, fix.getLat());
        insert.setObject(8, fix.getSpeedMps(), Types.DOUBLE);
        insert.setObject(9, fix.getHeadingDeg(), Types.DOUBLE);
        insert.setObject(10, fix.getAccuracyM(), Types.DOUBLE);
    }

    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
