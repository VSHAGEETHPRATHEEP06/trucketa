package io.github.vshageethpratheep06.trucketa.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The whole application against a real PostGIS, with the Flyway migration. Kafka listeners are not started: the
 * listener is called directly, and the topics are covered by the end-to-end run.
 */
@SpringBootTest(properties = "spring.kafka.listener.auto-startup=false")
@Testcontainers
class HistoryIT {

    // The image is amd64 only. Apple Silicon runs it under emulation, so it gets longer to start.
    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgis = new PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:17-3.7").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    static final Instant NOW = Instant.parse("2026-03-10T09:30:00Z");
    static final TestClock CLOCK = new TestClock();

    // The depot in Colombo, and a point 1 km north of it.
    static final double LAT = 6.9271;
    static final double LON = 79.8612;
    static final double ONE_KM_NORTH = LAT + 0.009042;

    @TestBean
    Clock clock;

    static Clock clock() {
        return CLOCK;
    }

    @Autowired
    HistoryListener listener;

    @Autowired
    FixHistory fixHistory;

    @Autowired
    Retention retention;

    @Autowired
    EtaHistory etaHistory;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void emptyHistory() {
        CLOCK.set(NOW);
        fixHistory.dropDaysBefore(LocalDate.MAX);
        jdbc.execute("TRUNCATE stop_event, eta_snapshot");
        etaHistory.forgetRoutesQuietSince(Instant.MAX);
    }

    @Test
    void aFixSentAgainIsStoredOnceAsFirstReceived() {
        GpsPing fix = fix("p-1", NOW.minusSeconds(60));
        GpsPing resent = GpsPing.newBuilder(fix).setReceivedTime(NOW.plusSeconds(30)).build();

        listener.onFixes(records(fix, resent));
        listener.onFixes(records(fix)); // the batch again, as after a crash before its offsets were committed

        assertThat(jdbc.queryForList("SELECT received_time FROM fix", Timestamp.class))
                .extracting(Timestamp::toInstant)
                .containsExactly(fix.getReceivedTime());
    }

    @Test
    void everyFieldIsStoredAndPositionsAreLongitudeFirstWithDistancesInMetres() {
        GpsPing depot = fix("p-1", NOW);
        GpsPing north = GpsPing.newBuilder(fix("p-2", NOW.plusSeconds(60))).setLat(ONE_KM_NORTH)
                .setHeadingDeg(null).setAccuracyM(null).build();

        listener.onFixes(records(depot, north));

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT device_time, truck_id, route_id, received_time, speed_mps, heading_deg, accuracy_m,
                       ST_Y(position::geometry) AS lat, ST_X(position::geometry) AS lon
                FROM fix WHERE ping_id = 'p-1'""");
        assertThat(((Timestamp) row.get("device_time")).toInstant()).isEqualTo(NOW);
        assertThat(((Timestamp) row.get("received_time")).toInstant()).isEqualTo(NOW.plusSeconds(2));
        assertThat(row).containsEntry("truck_id", "T-1").containsEntry("route_id", "R-1")
                .containsEntry("speed_mps", 8.5).containsEntry("heading_deg", 90.0).containsEntry("accuracy_m", 6.0)
                .containsEntry("lat", LAT).containsEntry("lon", LON);
        assertThat(jdbc.queryForMap("SELECT heading_deg, accuracy_m FROM fix WHERE ping_id = 'p-2'"))
                .as("not reported").containsEntry("heading_deg", null).containsEntry("accuracy_m", null);
        // Stored latitude first, the two points would be about 180 m apart.
        assertThat(jdbc.queryForObject("""
                SELECT ST_Distance(a.position, b.position) FROM fix a, fix b
                WHERE a.ping_id = 'p-1' AND b.ping_id = 'p-2'""", Double.class))
                .isCloseTo(1000.0, within(1.0));
    }

    @Test
    void eachUtcDayOfDeviceTimeHasItsOwnPartitionAndAFixFromBeforeRetentionIsCountedNotStored() {
        double before = tooOld();

        listener.onFixes(records(
                fix("p-1", NOW),
                fix("p-2", Instant.parse("2026-03-09T23:59:59.999Z")),
                fix("p-3", Instant.parse("2026-02-24T00:00:00Z")), // the first day kept: 14 days before NOW's
                fix("p-4", Instant.parse("2026-02-23T23:59:59.999Z"))));

        assertThat(partitions()).containsExactly("fix_p20260224", "fix_p20260309", "fix_p20260310");
        assertThat(pingIds()).containsExactly("p-3", "p-2", "p-1");
        assertThat(tooOld() - before).isEqualTo(1.0);
    }

    @Test
    void retentionDropsTheDaysThatHaveExpiredWithTheirStopEvents() {
        Instant yesterday = NOW.minus(Duration.ofDays(1));
        listener.onFixes(records(fix("p-1", yesterday), fix("p-2", NOW)));
        listener.onStopEvents(records(arrival(1, yesterday), arrival(2, NOW)));

        CLOCK.set(NOW.plus(Duration.ofDays(14))); // the first day kept is now NOW's
        retention.dropExpiredDays();

        assertThat(partitions()).containsExactly("fix_p20260310");
        assertThat(pingIds()).containsExactly("p-2");
        assertThat(jdbc.queryForList("SELECT stop_id FROM stop_event", String.class)).containsExactly("R-1-S02");

        listener.onFixes(records(fix("p-3", yesterday)));
        assertThat(partitions()).as("a late fix for a dropped day is not stored").containsExactly("fix_p20260310");
    }

    @Test
    void aPartitionDroppedByAnotherInstanceIsCreatedAgainWhenTheBatchIsRetried() {
        listener.onFixes(records(fix("p-1", NOW)));
        jdbc.execute(FixPartitions.drop(LocalDate.of(2026, 3, 10)));

        List<ConsumerRecord<String, GpsPing>> batch = records(fix("p-2", NOW));
        assertThatThrownBy(() -> listener.onFixes(batch)).isInstanceOf(DataAccessException.class);
        listener.onFixes(batch);

        assertThat(pingIds()).containsExactly("p-2");
    }

    @Test
    void aStopEventIsStoredOnceWithEveryField() {
        StopEvent arrival = arrival(3, NOW);

        listener.onStopEvents(records(arrival, arrival));
        listener.onStopEvents(records(arrival));

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM stop_event");
        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.getFirst();
        assertThat(((Timestamp) row.get("event_time")).toInstant()).isEqualTo(NOW);
        assertThat(((Timestamp) row.get("confirmed_time")).toInstant()).isEqualTo(NOW.plusSeconds(60));
        assertThat(row).containsEntry("event_id", arrival.getEventId()).containsEntry("route_id", "R-1")
                .containsEntry("truck_id", "T-1").containsEntry("plan_version", 2).containsEntry("stop_id", "R-1-S03")
                .containsEntry("sequence", 3).containsEntry("state", "AT_STOP")
                .containsEntry("previous_state", "APPROACHING").containsEntry("distance_m", 12.5)
                .containsEntry("dwell_seconds", 75.0).containsEntry("fix_count", 7)
                .containsEntry("max_speed_mps", 0.4).containsEntry("out_of_sequence", true)
                .containsEntry("from_backlog", false).containsEntry("detector", "dwell-v1")
                .containsEntry("planned_dwell_seconds", 120);
    }

    @Test
    void theEtasOfTheFirstProgressInEachMinuteAreStoredForEveryStopStillAhead() {
        Instant minute = Instant.parse("2026-03-10T09:30:00Z");
        RouteProgress first = progress(minute.plusSeconds(5), false);
        RouteProgress sameMinute = progress(minute.plusSeconds(35), false);
        RouteProgress next = progress(minute.plusSeconds(65), true); // the first stop passed

        listener.onProgress(records(first, sameMinute));
        listener.onProgress(records(next));
        etaHistory.forgetRoutesQuietSince(Instant.MAX); // as after a restart
        listener.onProgress(records(first, sameMinute, next)); // and the batches again

        assertThat(jdbc.queryForList("SELECT stop_id || ' ' || to_char(device_time AT TIME ZONE 'UTC', 'HH24:MI:SS') "
                + "FROM eta_snapshot ORDER BY minute, stop_id", String.class))
                .containsExactly("R-1-S01 09:30:05", "R-1-S02 09:30:05", "R-1-S02 09:31:05");
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM eta_snapshot WHERE stop_id = 'R-1-S01'");
        Instant eta = minute.plusSeconds(5 + 90);
        assertThat(((Timestamp) row.get("minute")).toInstant()).isEqualTo(minute);
        assertThat(((Timestamp) row.get("eta")).toInstant()).isEqualTo(eta);
        assertThat(((Timestamp) row.get("history_eta")).toInstant()).isEqualTo(eta.plusSeconds(30));
        assertThat(((Timestamp) row.get("window_start")).toInstant()).isEqualTo(eta.minusSeconds(60));
        assertThat(((Timestamp) row.get("window_end")).toInstant()).isEqualTo(eta.plusSeconds(150));
        assertThat(row).containsEntry("route_id", "R-1").containsEntry("plan_version", 2)
                .containsEntry("travel_times_version", "build-7");
    }

    @Test
    void retentionDeletesTheEtaSnapshotsOfExpiredDays() {
        listener.onProgress(records(progress(NOW.minus(Duration.ofDays(1)), false), progress(NOW, false)));

        CLOCK.set(NOW.plus(Duration.ofDays(14)));
        retention.dropExpiredDays();

        assertThat(jdbc.queryForList("SELECT DISTINCT device_time FROM eta_snapshot", Timestamp.class))
                .extracting(Timestamp::toInstant).containsExactly(NOW);
    }

    @Test
    void aRecordThatCouldNotBeReadIsSkipped() {
        List<ConsumerRecord<String, GpsPing>> batch = new ArrayList<>(records(fix("p-1", NOW)));
        batch.addFirst(new ConsumerRecord<>("gps-raw", 0, 41, "R-1", null));

        listener.onFixes(batch);

        assertThat(pingIds()).containsExactly("p-1");
    }

    private List<String> partitions() {
        return jdbc.queryForList("""
                SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
                WHERE i.inhparent = 'fix'::regclass ORDER BY 1""", String.class);
    }

    private List<String> pingIds() {
        return jdbc.queryForList("SELECT ping_id FROM fix ORDER BY device_time", String.class);
    }

    private double tooOld() {
        return meters.get("trucketa.history.fixes.too.old").counter().count();
    }

    private static GpsPing fix(String pingId, Instant deviceTime) {
        return GpsPing.newBuilder()
                .setPingId(pingId).setRouteId("R-1").setTruckId("T-1")
                .setDeviceTime(deviceTime).setReceivedTime(deviceTime.plusSeconds(2))
                .setLat(LAT).setLon(LON).setSpeedMps(8.5).setHeadingDeg(90.0).setAccuracyM(6.0)
                .build();
    }

    /** Route R-1 with two stops: both ahead, or the first passed. */
    private static RouteProgress progress(Instant time, boolean firstPassed) {
        return RouteProgress.newBuilder()
                .setRouteId("R-1").setTruckId("T-1").setPlanVersion(2).setDeviceTime(time)
                .setLat(LAT).setLon(LON).setDistanceAlongM(firstPassed ? 1000 : 100).setRouteLengthM(3000)
                .setOffRouteM(2).setOffRoute(false).setSpeedEstimateMps(10).setStatus(RouteStatus.IN_PROGRESS)
                .setStops(List.of(stop("R-1-S01", 1, firstPassed, time.plusSeconds(90)),
                        stop("R-1-S02", 2, false, time.plusSeconds(400))))
                .setTravelTimesVersion("build-7")
                .build();
    }

    private static StopProgress stop(String stopId, int sequence, boolean passed, Instant eta) {
        return StopProgress.newBuilder()
                .setStopId(stopId).setSequence(sequence).setPassed(passed).setDistanceRemainingM(passed ? 0 : 900)
                .setEta(passed ? null : eta).setHistoryEta(passed ? null : eta.plusSeconds(30))
                .setWindowStart(passed ? null : eta.minusSeconds(60)).setWindowEnd(passed ? null : eta.plusSeconds(150))
                .build();
    }

    private static StopEvent arrival(int sequence, Instant time) {
        String stopId = "R-1-S%02d".formatted(sequence);
        return StopEvent.newBuilder()
                .setEventId("R-1/2/%s/AT_STOP/%d".formatted(stopId, time.toEpochMilli()))
                .setRouteId("R-1").setTruckId("T-1").setPlanVersion(2).setStopId(stopId).setSequence(sequence)
                .setState(StopState.AT_STOP).setPreviousState(StopState.APPROACHING)
                .setEventTime(time).setConfirmedTime(time.plusSeconds(60))
                .setDistanceM(12.5).setDwellSeconds(75).setFixCount(7).setMaxSpeedMps(0.4).setOutOfSequence(true)
                .setPlannedDwellSeconds(120)
                .build();
    }

    @SafeVarargs
    private static <T> List<ConsumerRecord<String, T>> records(T... values) {
        List<ConsumerRecord<String, T>> records = new ArrayList<>();
        for (T value : values) {
            records.add(new ConsumerRecord<>("topic", 0, records.size(), "R-1", value));
        }
        return records;
    }

    /** A clock the test sets. */
    static final class TestClock extends Clock {

        private volatile Instant now = NOW;

        void set(Instant now) {
            this.now = now;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
