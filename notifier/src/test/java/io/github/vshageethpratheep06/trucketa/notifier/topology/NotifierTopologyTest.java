package io.github.vshageethpratheep06.trucketa.notifier.topology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.Topology;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;
import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.RouteNotifications;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.notification.Notifier;
import io.github.vshageethpratheep06.trucketa.streams.AvroSerdes;

/**
 * The real notifier topology with the default settings, run in memory: no broker, no Schema Registry. Records carry
 * the times tracking-streams gives them: the device time for progress, the confirming fix's time for stop events.
 */
class NotifierTopologyTest {

    static final Duration RETENTION = Duration.ofHours(36);

    private String scope;
    private Topology topology;
    private TopologyTestDriver driver;
    private TestInputTopic<String, RouteProgress> routeProgress;
    private TestInputTopic<String, StopEvent> stopEvents;
    private TestOutputTopic<String, Notification> notifications;

    @BeforeEach
    void start(TestInfo test) {
        scope = "notifier-" + test.getTestMethod().orElseThrow().getName();
        String registry = "mock://" + scope;
        StreamsBuilder builder = new StreamsBuilder();
        NotifierTopology.define(builder, NotifierTopics.defaults(), registry,
                new Notifier(Notifier.Settings.defaults()), RETENTION, Duration.ofMinutes(15));
        topology = builder.build();

        Properties config = new Properties();
        config.put(StreamsConfig.APPLICATION_ID_CONFIG, scope);
        config.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "unused:9092");
        config.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0);
        driver = new TopologyTestDriver(topology, config);

        Serde<RouteProgress> progressSerde = AvroSerdes.valueSerde(registry);
        Serde<StopEvent> stopEventSerde = AvroSerdes.valueSerde(registry);
        Serde<Notification> notificationSerde = AvroSerdes.valueSerde(registry);
        routeProgress = driver.createInputTopic("route-progress", new StringSerializer(),
                progressSerde.serializer());
        stopEvents = driver.createInputTopic("stop-events", new StringSerializer(), stopEventSerde.serializer());
        notifications = driver.createOutputTopic("notifications", new StringDeserializer(),
                notificationSerde.deserializer());
    }

    @AfterEach
    void stop() {
        driver.close();
        MockSchemaRegistry.dropScope(scope);
    }

    @Test
    void progressAndStopEventsShareOneTaskPerRouteAndOneStore() {
        assertThat(topology.describe().subtopologies()).hasSize(1);
        assertThat(topology.describe().toString())
                .contains("Processor: " + NotifierTopology.TELL_WINDOWS + " (stores: [" + NotifierTopology.STORE + "])")
                .contains("Processor: " + NotifierTopology.TELL_ARRIVALS + " (stores: [" + NotifierTopology.STORE + "])");
    }

    @Test
    void eachStopIsToldItsWindowOnceTheTruckIsOnItsWayAndNothingIsStoredBefore() {
        send(progress("R-1", at("09:00:00"), 0, stop("S01", at("09:10:20"), at("09:15:40"))));
        assertThat(notifications.isEmpty()).as("still at the depot").isTrue();
        assertThat(store().get("R-1")).as("nothing stored before the first message").isNull();

        send(progress("R-1", at("09:00:30"), 12, stop("S01", at("09:10:20"), at("09:15:40"))));
        send(progress("R-1", at("09:01:00"), 40, stop("S01", at("09:10:50"), at("09:16:10"))));

        List<TestRecord<String, Notification>> sent = notifications.readRecordsToList();
        assertThat(sent).as("told once, with the route as key and the time of the update behind it")
                .extracting(TestRecord::key, TestRecord::getRecordTime)
                .containsExactly(tuple("R-1", at("09:00:30")));
        assertThat(sent.getFirst().value())
                .extracting(Notification::getNotificationId, Notification::getKind, Notification::getWindowStart,
                        Notification::getWindowEnd)
                .containsExactly("R-1/S01/WINDOW/2026-12-12T09:00:30Z", NotificationKind.WINDOW, at("09:10:00"),
                        at("09:16:00"));
        assertThat(store().get("R-1").getUpdatedAt()).isEqualTo(at("09:00:30"));
    }

    @Test
    void aWindowThatMovesTooFarIsToldAgainNoSoonerThanTheMinimumInterval() {
        send(progress("R-1", at("09:00:30"), 12, stop("S01", at("09:10:20"), at("09:15:40"))));
        send(progress("R-1", at("09:02:00"), 90, stop("S01", at("09:20:00"), at("09:26:00"))));
        send(progress("R-1", at("09:05:30"), 300, stop("S01", at("09:20:00"), at("09:26:00"))));

        assertThat(notifications.readRecordsToList())
                .extracting(TestRecord::getRecordTime, r -> r.value().getKind(), r -> r.value().getSequence(),
                        r -> r.value().getWindowStart(), r -> r.value().getPreviousStart())
                .containsExactly(
                        tuple(at("09:00:30"), NotificationKind.WINDOW, 1, at("09:10:00"), null),
                        tuple(at("09:05:30"), NotificationKind.WINDOW_CHANGED, 2, at("09:20:00"), at("09:10:00")));
    }

    @Test
    void theArrivalIsToldOnceAndThenNoMoreWindowsForTheStop() {
        send(progress("R-1", at("09:00:30"), 12, stop("S01", at("09:10:20"), at("09:15:40"))));
        send(event("R-1", "S01", StopState.APPROACHING, at("09:13:50"), at("09:13:50")));
        send(event("R-1", "S01", StopState.AT_STOP, at("09:14:10"), at("09:15:10")));
        send(event("R-1", "S01", StopState.AT_STOP, at("09:14:10"), at("09:15:10"))); // a copy
        send(progress("R-1", at("09:16:00"), 700, stop("S01", at("09:40:00"), at("09:50:00"))));

        assertThat(notifications.readRecordsToList())
                .extracting(TestRecord::getRecordTime, r -> r.value().getNotificationId(),
                        r -> r.value().getArrivedAt())
                .containsExactly(
                        tuple(at("09:00:30"), "R-1/S01/WINDOW/2026-12-12T09:00:30Z", null),
                        tuple(at("09:15:10"), "R-1/S01/ARRIVED/2026-12-12T09:15:10Z", at("09:14:10")));
    }

    @Test
    void eachRouteHasItsOwnState() {
        send(progress("R-1", at("09:00:30"), 12, stop("S01", at("09:10:20"), at("09:15:40"))));
        send(progress("R-2", at("09:00:40"), 12, stop("S01", at("09:30:00"), at("09:40:00"))));
        send(event("R-2", "S01", StopState.AT_STOP, at("09:35:00"), at("09:36:00")));
        send(progress("R-1", at("09:01:00"), 40, stop("S01", at("09:10:20"), at("09:15:40"))));

        assertThat(notifications.readKeyValuesToList()).extracting(kv -> kv.key, kv -> kv.value.getKind())
                .containsExactly(
                        tuple("R-1", NotificationKind.WINDOW),
                        tuple("R-2", NotificationKind.WINDOW),
                        tuple("R-2", NotificationKind.ARRIVED));
    }

    @Test
    void aRouteWithoutAMessageForTheRetentionPeriodIsForgotten() {
        Instant day1 = at("09:00:30");
        send(progress("R-1", day1, 12, stop("S01", day1.plusSeconds(600), day1.plusSeconds(900))));
        Instant later = day1.plus(Duration.ofHours(35));
        send(progress("R-2", later, 12, stop("S01", later.plusSeconds(600), later.plusSeconds(900))));
        assertThat(routesKept()).as("35 h of stream time on").containsExactlyInAnyOrder("R-1", "R-2");

        Instant past = day1.plus(Duration.ofHours(37));
        send(progress("R-2", past, 600, stop("S01", later.plusSeconds(600), later.plusSeconds(900))));
        assertThat(routesKept()).as("37 h on: R-1 is forgotten, R-2 told 2 h ago is kept").containsExactly("R-2");
    }

    @Test
    void everyMessageSentIsCountedByTheProcessorThatSentIt() {
        send(progress("R-1", at("09:00:30"), 12, stop("S01", at("09:10:20"), at("09:15:40")),
                stop("S02", at("09:25:00"), at("09:38:10"))));
        send(event("R-1", "S01", StopState.AT_STOP, at("09:14:10"), at("09:15:10")));

        assertThat(sent(NotifierTopology.TELL_WINDOWS)).isEqualTo(2);
        assertThat(sent(NotifierTopology.TELL_ARRIVALS)).isEqualTo(1);
    }

    @Test
    void aRecordWithoutAValueIsSkipped() {
        routeProgress.pipeInput("R-1", null, at("09:00:00"));
        stopEvents.pipeInput("R-1", null, at("09:00:00"));
        send(progress("R-1", at("09:00:30"), 12, stop("S01", at("09:10:20"), at("09:15:40"))));

        assertThat(notifications.readValuesToList()).extracting(Notification::getKind)
                .containsExactly(NotificationKind.WINDOW);
    }

    private void send(RouteProgress progress) {
        routeProgress.pipeInput(progress.getRouteId(), progress, progress.getDeviceTime());
    }

    private void send(StopEvent event) {
        stopEvents.pipeInput(event.getRouteId(), event, event.getConfirmedTime());
    }

    private KeyValueStore<String, RouteNotifications> store() {
        return driver.getKeyValueStore(NotifierTopology.STORE);
    }

    private List<String> routesKept() {
        List<String> routes = new ArrayList<>();
        try (var all = store().all()) {
            all.forEachRemaining((KeyValue<String, RouteNotifications> route) -> routes.add(route.key));
        }
        return routes;
    }

    /** Read from the Kafka Streams metric that production exports. */
    private long sent(String processor) {
        return driver.metrics().entrySet().stream()
                .filter(metric -> metric.getKey().group().equals("stream-processor-node-metrics")
                        && metric.getKey().name().equals(NotifyProcessor.SENT_METRIC + "-total")
                        && processor.equals(metric.getKey().tags().get("processor-node-id")))
                .mapToLong(metric -> Math.round((Double) metric.getValue().metricValue()))
                .sum();
    }

    static Instant at(String time) {
        return Instant.parse("2026-12-12T" + time + "Z");
    }

    static RouteProgress progress(String routeId, Instant deviceTime, double drivenSeconds, StopProgress... stops) {
        return RouteProgress.newBuilder()
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setPlanVersion(2)
                .setDeviceTime(deviceTime)
                .setLat(6.9271)
                .setLon(79.8612)
                .setDistanceAlongM(drivenSeconds * 10)
                .setRouteLengthM(20_000)
                .setOffRouteM(3)
                .setOffRoute(false)
                .setSpeedEstimateMps(10)
                .setStatus(RouteStatus.IN_PROGRESS)
                .setStops(new ArrayList<>(List.of(stops)))
                .setEtaModel("history-v2")
                .setDrivenSeconds(drivenSeconds)
                .setTravelTimesVersion("build-7")
                .build();
    }

    static StopProgress stop(String stopId, Instant windowStart, Instant windowEnd) {
        return StopProgress.newBuilder()
                .setStopId(stopId)
                .setSequence(Integer.parseInt(stopId.substring(1)))
                .setPassed(false)
                .setDistanceRemainingM(5_000)
                .setHistoryEta(windowStart.plusSeconds(120))
                .setWindowStart(windowStart)
                .setWindowEnd(windowEnd)
                .build();
    }

    static StopEvent event(String routeId, String stopId, StopState state, Instant eventTime,
                           Instant confirmedTime) {
        return StopEvent.newBuilder()
                .setEventId(routeId + "/2/" + stopId + "/" + state + "/" + eventTime)
                .setRouteId(routeId)
                .setTruckId("T-" + routeId)
                .setPlanVersion(2)
                .setStopId(stopId)
                .setSequence(Integer.parseInt(stopId.substring(1)))
                .setState(state)
                .setPreviousState(StopState.EN_ROUTE)
                .setEventTime(eventTime)
                .setConfirmedTime(confirmedTime)
                .setDistanceM(12)
                .build();
    }
}
