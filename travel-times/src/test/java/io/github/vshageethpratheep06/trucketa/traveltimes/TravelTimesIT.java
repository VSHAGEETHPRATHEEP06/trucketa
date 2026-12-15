package io.github.vshageethpratheep06.trucketa.traveltimes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.github.vshageethpratheep06.trucketa.contracts.HourPace;
import io.github.vshageethpratheep06.trucketa.contracts.PaceSource;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.contracts.WindowBin;
import io.github.vshageethpratheep06.trucketa.contracts.WindowCalibration;

/**
 * The job against a real PostGIS, holding the history service's tables as its own migration makes them, and a real
 * Kafka broker. Schema Registry is Confluent's in-memory mock. A tile needs 2 traversals here for a pace of its own.
 */
@SpringBootTest(properties = {
        "trucketa.travel-times.run-on-startup=false",
        "trucketa.travel-times.min-samples=2",
        "trucketa.travel-times.min-predictions=20",
        "spring.kafka.producer.properties.schema.registry.url=" + TravelTimesIT.REGISTRY})
@Testcontainers
class TravelTimesIT {

    static final String REGISTRY = "mock://travel-times-it";
    static final String TOPIC = "segment-travel-times";
    static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");

    // The depot in Colombo, and metres north of it in degrees of latitude.
    static final double DEPOT_LAT = 6.9271;
    static final double DEPOT_LON = 79.8612;
    static final double METRES_PER_DEGREE = 6_371_008.8 * Math.PI / 180;

    // Three weekdays with a drive each at 08:00, and the night after them.
    static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);
    static final LocalDate WEDNESDAY = LocalDate.of(2026, 12, 2);
    static final Instant THURSDAY_1AM = at(LocalDate.of(2026, 12, 3), 1);
    static final Instant THURSDAY_4AM = at(LocalDate.of(2026, 12, 3), 4);
    static final int EIGHT_AM = 8; // the weekday hour bucket

    // Tiles north of the depot's: the drive's stop, 1.5 km north, is in the third.
    static final String DEPOT_TILE = "16/47306/31503";
    static final String STOP_TILE = "16/47306/31501";

    static final String SUMMARIES = """
            SELECT day, segment_id, bucket, traversals, seconds, metres, bins::text
            FROM travel_times.tile_day ORDER BY day, segment_id, bucket""";

    // The image is amd64 only. Apple Silicon runs it under emulation, so it gets longer to start.
    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgis = new PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:17-3.7").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    @Container
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0");

    /** The publisher builds its producer from {@code spring.kafka.*}, so the broker's address goes there. */
    @DynamicPropertySource
    static void kafkaAddress(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @BeforeAll
    static void historyTablesAndTopic() throws Exception {
        // As deployed: the history service has made its tables with its own migration.
        Flyway.configure()
                .dataSource(postgis.getJdbcUrl(), postgis.getUsername(), postgis.getPassword())
                .locations("filesystem:../history/src/main/resources/db/migration")
                .load()
                .migrate();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1)
                    .configs(Map.of("cleanup.policy", "compact")))).all().get();
        }
    }

    @Autowired
    TravelTimesJob job;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void emptyTables() {
        jdbc.execute("TRUNCATE fix, stop_event, eta_snapshot, travel_times.tile_day, travel_times.rollup");
    }

    @Test
    void rollsUpTheWindowLeavesTimeAtStopsOutAndPublishesTheBuildWithTheCityLast() {
        for (LocalDate day = MONDAY; !day.isAfter(WEDNESDAY); day = day.plusDays(1)) {
            drive("R-" + day, at(day, EIGHT_AM));
        }
        long offset = logEnd();

        TravelTimesJob.Result result = job.run(THURSDAY_4AM);

        assertThat(result.rolledUp()).hasSize(28).endsWith(WEDNESDAY);
        assertThat(jdbc.queryForList("SELECT routes || '/' || fixes || '/' || traversals || '/' || stop_visits"
                + " FROM travel_times.rollup WHERE routes > 0 ORDER BY day", String.class))
                .as("routes/fixes/traversals/stop visits").containsExactly("1/421/6/1", "1/421/6/1", "1/421/6/1");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM travel_times.rollup", Integer.class)).isEqualTo(28);

        List<SegmentTravelTimes> build = buildPublishedAfter(offset);
        assertThat(build).extracting(SegmentTravelTimes::getSegmentId).containsExactly(
                "16/47306/31499", "16/47306/31500", STOP_TILE, "16/47306/31502", DEPOT_TILE, "city");
        assertThat(build).allSatisfy(record -> {
            assertThat(record.getModelVersion()).isEqualTo(result.model().version()).isEqualTo("2026-12-02T22:30:00Z");
            assertThat(record.getZone()).isEqualTo("Asia/Colombo");
            assertThat(record.getHours()).hasSize(48);
        });
        // Driven at 10 m/s: 100 s/km. The stop's tile was crossed twice a day, before and after the stop, and its
        // 2 minutes at the stop are left out; with them, it would be crossed at about 300 s/km.
        HourPace stopTile = segment(build, STOP_TILE).getHours().get(EIGHT_AM);
        assertThat(stopTile.getSamples()).isEqualTo(6);
        assertThat(stopTile.getMeanSecondsPerKm()).isCloseTo(100, within(0.01));
        assertThat(stopTile.getSource()).isEqualTo(PaceSource.TILE);
        HourPace city = segment(build, "city").getHours().get(EIGHT_AM);
        assertThat(city.getSamples()).isEqualTo(18);
        assertThat(city.getMeanSecondsPerKm()).isCloseTo(100, within(0.01));
        // Each stop took 120 s against 100 s planned; at least 2 visits make a dwell ratio in this test.
        assertThat(segment(build, "city").getDwell().getVisits()).isEqualTo(3);
        assertThat(segment(build, "city").getDwell().getRatio()).isCloseTo(1.2, within(1e-9));
        assertThat(segment(build, STOP_TILE).getDwell()).isNull();
    }

    @Test
    void calibratesDeliveryWindowsOnTheEtasOfTheWeekAndScoresTheWindowsThatWereShown() {
        String route = "R-" + WEDNESDAY;
        Instant start = at(WEDNESDAY, EIGHT_AM);
        drive(route, start);
        Instant arrived = start.plusSeconds(150); // drive()'s arrival at its stop
        for (int k = 1; k <= 20; k++) {
            // Made k minutes before the arrival, for k seconds before it: k seconds late.
            Instant made = arrived.minus(Duration.ofMinutes(k));
            if (k <= 10) {
                snapshot(route, made, arrived.minusSeconds(k), arrived.minusSeconds(60), arrived.plusSeconds(60));
            } else if (k <= 15) {
                snapshot(route, made, arrived.minusSeconds(k), arrived.plusSeconds(10), arrived.plusSeconds(70));
            } else {
                snapshot(route, made, arrived.minusSeconds(k), null, null); // before windows were calibrated
            }
        }
        snapshot(route, arrived.plusSeconds(30), arrived.plusSeconds(90), null, null); // made after the arrival
        snapshot("R-never-there", arrived.minusSeconds(600), arrived, null, null);
        long offset = logEnd();

        TravelTimesJob.Result result = job.run(THURSDAY_4AM);

        assertThat(result.etas().errors().predictions()).as("only ETAs made before their stop's arrival").isEqualTo(20);
        assertThat(result.etas().windows()).isEqualTo(15);
        assertThat(result.etas().early()).as("arrivals before their window").isEqualTo(5);
        assertThat(result.etas().late()).isZero();
        // 20 ETAs, 1 to 20 s late, pooled into one bin: of 20 sorted, the 1st to the 20th.
        WindowCalibration windows = segment(buildPublishedAfter(offset), "city").getWindows();
        assertThat(windows.getCoverage()).isEqualTo(0.9);
        assertThat(windows.getBins()).containsExactly(new WindowBin(0, 20L, 1.0, 20.0));
    }

    @Test
    void runningAgainRollsUpNothingAgainAndPublishesTheSamePacesUnderANewVersion() {
        drive("R-1", at(WEDNESDAY, EIGHT_AM));
        job.run(THURSDAY_4AM);
        List<Map<String, Object>> summaries = jdbc.queryForList(SUMMARIES);
        long offset = logEnd();

        TravelTimesJob.Result again = job.run(THURSDAY_4AM.plus(Duration.ofHours(1)));

        assertThat(again.rolledUp()).isEmpty();
        assertThat(jdbc.queryForList(SUMMARIES)).isEqualTo(summaries);
        List<SegmentTravelTimes> build = buildPublishedAfter(offset);
        assertThat(build).extracting(SegmentTravelTimes::getModelVersion).containsOnly("2026-12-02T23:30:00Z");
        assertThat(segment(build, STOP_TILE).getHours().get(EIGHT_AM).getMeanSecondsPerKm())
                .isCloseTo(100, within(0.01));
    }

    @Test
    void aDayRolledUpBeforeItsLateUploadsWereInIsRolledUpAgainOnce() {
        drive("R-1", at(WEDNESDAY, EIGHT_AM));
        assertThat(job.run(THURSDAY_1AM).rolledUp()).hasSize(28);
        drive("R-2", at(WEDNESDAY, 9)); // uploaded late, after a day without signal

        assertThat(job.run(THURSDAY_4AM).rolledUp()).containsExactly(WEDNESDAY);
        assertThat(job.run(THURSDAY_4AM.plus(Duration.ofHours(1))).rolledUp()).isEmpty();

        assertThat(jdbc.queryForObject("SELECT routes FROM travel_times.rollup WHERE day = ?", Integer.class,
                WEDNESDAY)).isEqualTo(2);
    }

    @Test
    void aRollupIsNotReplacedByOneFromFewerFixes() {
        drive("R-1", at(WEDNESDAY, EIGHT_AM));
        job.run(THURSDAY_1AM);
        jdbc.execute("TRUNCATE fix"); // the history service has dropped the day

        job.run(THURSDAY_4AM);

        assertThat(jdbc.queryForObject("SELECT fixes FROM travel_times.rollup WHERE day = ?", Long.class, WEDNESDAY))
                .isEqualTo(421);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM travel_times.tile_day", Integer.class)).isEqualTo(5);
    }

    @Test
    void summariesOlderThanKeptAreDeleted() {
        LocalDate longAgo = WEDNESDAY.minusDays(60);
        jdbc.update("INSERT INTO travel_times.rollup VALUES (?, ?, 1, 421, 1)", longAgo,
                at(longAgo, 12).atOffset(ZoneOffset.UTC));
        jdbc.update("INSERT INTO travel_times.tile_day VALUES (?, ?, 8, 1, 60, 600, ?)", longAgo, DEPOT_TILE,
                new int[64]);

        job.run(THURSDAY_4AM);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM travel_times.rollup WHERE day = ?", Integer.class,
                longAgo)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM travel_times.tile_day", Integer.class)).isZero();
    }

    @Test
    void withNoTraversalsNothingIsPublished() {
        long offset = logEnd();

        TravelTimesJob.Result result = job.run(THURSDAY_4AM);

        assertThat(result.model()).isNull();
        assertThat(logEnd()).as("not even an aborted transaction").isEqualTo(offset);
    }

    /**
     * A truck driving north from the depot at 10 m/s with a fix every second: 1.5 km to its stop, 2 minutes there,
     * then 1.5 km on. 421 fixes. The arrival detector's events say when it was at the stop.
     */
    private void drive(String routeId, Instant start) {
        LocalDate day = LocalDate.ofInstant(start, ZoneOffset.UTC);
        jdbc.execute("CREATE TABLE IF NOT EXISTS fix_p%s PARTITION OF fix FOR VALUES FROM ('%s') TO ('%s')"
                .formatted(DateTimeFormatter.BASIC_ISO_DATE.format(day), day.atStartOfDay(ZoneOffset.UTC),
                        day.plusDays(1).atStartOfDay(ZoneOffset.UTC)));
        List<Object[]> fixes = new ArrayList<>();
        for (int second = 0; second <= 420; second++) {
            double north = second < 150 ? 10.0 * second : second <= 270 ? 1500 : 1500 + 10.0 * (second - 270);
            Instant time = start.plusSeconds(second);
            fixes.add(new Object[] {time.atOffset(ZoneOffset.UTC), "T-" + routeId, routeId + "-" + second, routeId,
                    time.atOffset(ZoneOffset.UTC), DEPOT_LON, DEPOT_LAT + north / METRES_PER_DEGREE});
        }
        jdbc.batchUpdate("""
                INSERT INTO fix (device_time, truck_id, ping_id, route_id, received_time, position)
                VALUES (?, ?, ?, ?, ?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography)""", fixes);
        stopEvent(routeId, "AT_STOP", "APPROACHING", start.plusSeconds(150), 60);
        stopEvent(routeId, "DEPARTED", "AT_STOP", start.plusSeconds(270), 120);
    }

    /** A stop event at a stop with 100 s of planned dwell: the truck had been there {@code dwellSeconds}. */
    private void stopEvent(String routeId, String state, String previousState, Instant time, double dwellSeconds) {
        jdbc.update("""
                INSERT INTO stop_event (event_id, route_id, truck_id, plan_version, stop_id, sequence, state,
                    previous_state, event_time, confirmed_time, distance_m, dwell_seconds, fix_count, max_speed_mps,
                    out_of_sequence, from_backlog, detector, planned_dwell_seconds)
                VALUES (?, ?, ?, 1, 'S1', 1, ?, ?, ?, ?, 5, ?, 60, 0.4, false, false, 'dwell-v1', 100)""",
                routeId + "/1/S1/" + state + "/" + time, routeId, "T-" + routeId, state, previousState,
                time.atOffset(ZoneOffset.UTC), time.plusSeconds(60).atOffset(ZoneOffset.UTC), dwellSeconds);
    }

    /** A snapshot of stop S1's ETAs, as the history service stores them from route progress. */
    private void snapshot(String routeId, Instant made, Instant historyEta, Instant windowStart, Instant windowEnd) {
        jdbc.update("""
                INSERT INTO eta_snapshot (route_id, stop_id, minute, plan_version, device_time, eta, history_eta,
                                          window_start, window_end, travel_times_version)
                VALUES (?, 'S1', ?, 1, ?, ?, ?, ?, ?, 'build-1')""", routeId,
                utc(made.truncatedTo(ChronoUnit.MINUTES)), utc(made), utc(historyEta), utc(historyEta),
                utc(windowStart), utc(windowEnd));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant at(LocalDate day, int hour) {
        return LocalDateTime.of(day, LocalTime.of(hour, 0)).atZone(COLOMBO).toInstant();
    }

    private static SegmentTravelTimes segment(List<SegmentTravelTimes> build, String segmentId) {
        return build.stream().filter(record -> record.getSegmentId().equals(segmentId)).findFirst().orElseThrow();
    }

    private static KafkaConsumer<String, SegmentTravelTimes> consumer(String isolationLevel) {
        return new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, isolationLevel,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class,
                "schema.registry.url", REGISTRY,
                "specific.avro.reader", true));
    }

    /** Where the topic ends now, uncommitted records included: anything a run publishes comes after it. */
    private static long logEnd() {
        TopicPartition partition = new TopicPartition(TOPIC, 0);
        try (KafkaConsumer<String, SegmentTravelTimes> consumer = consumer("read_uncommitted")) {
            return consumer.endOffsets(List.of(partition)).get(partition);
        }
    }

    /**
     * The build published after {@code offset}, up to its city record, as a reader of committed records sees it.
     * The producer's commit returns before the broker has marked the records committed, so this waits for them.
     */
    private static List<SegmentTravelTimes> buildPublishedAfter(long offset) {
        TopicPartition partition = new TopicPartition(TOPIC, 0);
        List<SegmentTravelTimes> records = new ArrayList<>();
        try (KafkaConsumer<String, SegmentTravelTimes> consumer = consumer("read_committed")) {
            consumer.assign(List.of(partition));
            consumer.seek(partition, offset);
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while ((records.isEmpty() || !records.getLast().getSegmentId().equals(ModelPublisher.CITY))
                    && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(200)).forEach(record -> records.add(record.value()));
            }
        }
        return records;
    }
}
