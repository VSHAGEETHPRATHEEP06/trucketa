package io.github.vshageethpratheep06.trucketa.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.github.vshageethpratheep06.trucketa.api.live.LiveUpdates;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.CustomerNotification;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Route;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.StopStatus;
import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole application against a real Redis. Kafka listeners are not started: the listener is called directly,
 * and the topics are covered by the end-to-end run.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.kafka.listener.auto-startup=false")
@Testcontainers
class TrackingApiIT {

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:8.12-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    RouteStore store;

    @Autowired
    TrackingListener listener;

    @Autowired
    LiveUpdates live;

    @Autowired
    RedisMessageListenerContainer liveUpdatesContainer;

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    TrackingApiProperties properties;

    @Autowired
    Clock clock;

    @Autowired
    JsonMapper json;

    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void emptyRedis() {
        redisTemplate.execute(connection -> {
            connection.serverCommands().flushAll();
            return null;
        }, true);
    }

    @Test
    void progressThatIsNotNewerIsNeitherStoredNorPublished() {
        assertThat(store.saveProgress(Routes.progressView("R-1", 60))).isTrue();

        assertThat(store.saveProgress(Routes.progressView("R-1", 30))).isFalse();
        assertThat(store.saveProgress(Routes.progressView("R-1", 60))).isFalse();

        assertThat(store.progress("R-1")).hasValue(Routes.progressView("R-1", 60));
    }

    @Test
    void aBatchIsTakenInOrderAndEachUpdateCountsOnlyIfNewerThanTheRoutesLatest() {
        store.saveProgress(Routes.progressView("R-2", 120));

        assertThat(store.saveProgress(List.of(
                Routes.progressView("R-1", 60),
                Routes.progressView("R-1", 30),    // older than the one before it in the batch
                Routes.progressView("R-2", 90),    // older than the one stored
                Routes.progressView("R-1", 90),
                Routes.progressView("R-2", 150),
                Routes.progressView("R-1", 90))))  // the same again
                .containsExactly(true, false, false, true, true, false);

        assertThat(store.progress("R-1")).hasValue(Routes.progressView("R-1", 90));
        assertThat(store.progress("R-2")).hasValue(Routes.progressView("R-2", 150));
        assertThat(redisTemplate.opsForZSet().score(RouteStore.ROUTES, "R-1")).isNotNull();
        assertThat(redisTemplate.getExpire(RouteStore.progressKey("R-1"), TimeUnit.HOURS)).isBetween(35L, 36L);
        assertThat(redisTemplate.getExpire(RouteStore.progressTimeKey("R-1"), TimeUnit.HOURS)).isBetween(35L, 36L);
        assertThat(store.saveProgress(List.of())).isEmpty();
    }

    @Test
    void progressIsStillSavedAfterRedisHasForgottenTheScript() {
        assertThat(store.saveProgress(Routes.progressView("R-1", 60))).isTrue();
        redisTemplate.execute(connection -> {
            connection.scriptingCommands().scriptFlush(); // as after a restart of Redis
            return null;
        }, true);

        assertThat(store.saveProgress(Routes.progressView("R-1", 90))).isTrue();
        assertThat(store.saveProgress(Routes.progressView("R-1", 75))).isFalse();
    }

    @Test
    void stopChangesBuildEachStopsStatusAndARepeatedOrOlderChangeIsIgnored() {
        store.savePlan(Routes.planView("R-1"));

        assertThat(store.saveStopChange(Routes.stopChange("R-1", 1, StopState.APPROACHING, 100))).isTrue();
        assertThat(store.saveStopChange(Routes.stopChange("R-1", 1, StopState.AT_STOP, 220))).isTrue();
        assertThat(store.saveStopChange(Routes.stopChange("R-1", 1, StopState.AT_STOP, 220))).as("again").isFalse();
        assertThat(store.saveStopChange(Routes.stopChange("R-1", 1, StopState.APPROACHING, 100))).as("old").isFalse();
        assertThat(store.saveStopChange(Routes.stopChange("R-1", 2, StopState.APPROACHING, 230))).isTrue();
        assertThat(store.saveStopChange(Routes.stopChange("R-1", 9, StopState.APPROACHING, 240))).isTrue();

        assertThat(store.route("R-1")).hasValueSatisfying(route -> assertThat(route.stops())
                .as("in plan order, and only stops in the plan")
                .extracting(StopStatus::stopId, StopStatus::state, StopStatus::arrivedAt)
                .containsExactly(
                        tuple("R-1-S01", "AT_STOP", Routes.T0.plusSeconds(160)),
                        tuple("R-1-S02", "APPROACHING", null)));
        assertThat(redisTemplate.getExpire(RouteStore.stopsKey("R-1"), TimeUnit.HOURS)).isBetween(35L, 36L);
    }

    @Test
    void aMessageToACustomerIsStoredAndPublishedOnceHoweverOftenItArrives() {
        CustomerNotification window = Routes.notificationView("R-1", 1, NotificationKind.WINDOW, 1, 30);
        CustomerNotification changed = Routes.notificationView("R-1", 1, NotificationKind.WINDOW_CHANGED, 2, 400);
        CustomerNotification other = Routes.notificationView("R-1", 2, NotificationKind.WINDOW, 1, 30);

        assertThat(store.saveNotification(changed)).isTrue();
        assertThat(store.saveNotification(window)).as("arriving late").isTrue();
        assertThat(store.saveNotification(window)).as("a copy").isFalse();
        assertThat(store.saveNotification(other)).isTrue();

        assertThat(store.notifications("R-1")).as("oldest first")
                .extracting(CustomerNotification::stopId, CustomerNotification::kind)
                .containsExactly(
                        tuple("R-1-S01", "WINDOW"),
                        tuple("R-1-S02", "WINDOW"),
                        tuple("R-1-S01", "WINDOW_CHANGED"));
        assertThat(store.notifications("R-404")).isEmpty();
        assertThat(redisTemplate.getExpire(RouteStore.notificationsKey("R-1"), TimeUnit.HOURS)).isBetween(35L, 36L);
    }

    @Test
    void routesListsActiveRoutesAndDropsOnesPastRetention() throws Exception {
        store.savePlan(Routes.planView("R-1"));
        store.saveProgress(Routes.progressView("R-1", 60));
        store.savePlan(Routes.planView("R-2"));
        redisTemplate.opsForZSet().add(RouteStore.ROUTES, "R-old",
                clock.millis() - properties.retention().toMillis() - 1_000);

        Route[] routes = json.readValue(get("/v1/routes"), Route[].class);

        assertThat(routes).extracting(r -> r.plan().routeId()).containsExactlyInAnyOrder("R-1", "R-2");
        assertThat(routes).filteredOn(r -> r.plan().routeId().equals("R-2")).singleElement()
                .extracting(Route::progress).isNull();
        assertThat(redisTemplate.opsForZSet().score(RouteStore.ROUTES, "R-old")).isNull();
        assertThat(redisTemplate.getExpire(RouteStore.planKey("R-1"), TimeUnit.HOURS)).isBetween(35L, 36L);
    }

    @Test
    void aBrowserGetsTheCurrentStateThenEveryNewerUpdateOfItsRoute() throws Exception {
        store.savePlan(Routes.planView("R-1"));
        store.saveProgress(Routes.progressView("R-1", 60));
        store.saveStopChange(Routes.stopChange("R-1", 1, StopState.APPROACHING, 50));
        store.saveNotification(Routes.notificationView("R-1", 1, NotificationKind.WINDOW, 1, 30));
        await().atMost(Duration.ofSeconds(10)).until(liveUpdatesContainer::isListening);

        HttpClient client = HttpClient.newHttpClient();
        try {
            BlockingQueue<String> events = new LinkedBlockingQueue<>();
            HttpResponse<Stream<String>> response = client.send(
                    HttpRequest.newBuilder(uri("/v1/routes/R-1/stream")).header("Accept", "text/event-stream").build(),
                    HttpResponse.BodyHandlers.ofLines());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                    type -> assertThat(type).startsWith("text/event-stream"));
            Thread.ofVirtual().start(() -> {
                try (Stream<String> lines = response.body()) {
                    lines.filter(line -> line.startsWith("event:") || line.startsWith("data:")).forEach(events::add);
                } catch (UncheckedIOException closedByTheTest) {
                    // shutdownNow() below ends the stream
                }
            });

            assertThat(events.poll(10, TimeUnit.SECONDS)).isEqualTo("event:progress");
            assertThat(events.poll(10, TimeUnit.SECONDS)).contains("\"deviceTime\":\"2026-12-11T08:01:00Z\"");
            assertThat(events.poll(10, TimeUnit.SECONDS)).isEqualTo("event:stop");
            assertThat(events.poll(10, TimeUnit.SECONDS)).contains("\"state\":\"APPROACHING\"");
            assertThat(events.poll(10, TimeUnit.SECONDS)).isEqualTo("event:notification");
            assertThat(events.poll(10, TimeUnit.SECONDS)).contains("\"kind\":\"WINDOW\"");
            await().atMost(Duration.ofSeconds(10)).until(() -> live.subscriberCount() == 1);

            store.saveProgress(List.of( // one batch: published back to back, and received in that order
                    Routes.progressView("R-1", 120),
                    Routes.progressView("R-2", 150),  // another route: not on this stream
                    Routes.progressView("R-1", 90),   // older: not published
                    Routes.progressView("R-1", 180)));

            assertThat(events.poll(10, TimeUnit.SECONDS)).isEqualTo("event:progress");
            assertThat(events.poll(10, TimeUnit.SECONDS)).contains("\"deviceTime\":\"2026-12-11T08:02:00Z\"");
            assertThat(events.poll(10, TimeUnit.SECONDS)).isEqualTo("event:progress");
            assertThat(events.poll(10, TimeUnit.SECONDS))
                    .contains("\"routeId\":\"R-1\"")
                    .contains("\"deviceTime\":\"2026-12-11T08:03:00Z\"");

            store.saveStopChange(Routes.stopChange("R-1", 1, StopState.AT_STOP, 200));

            assertThat(events.poll(10, TimeUnit.SECONDS)).isEqualTo("event:stop");
            assertThat(events.poll(10, TimeUnit.SECONDS))
                    .contains("\"state\":\"AT_STOP\"")
                    .contains("\"arrivedAt\":\"2026-12-11T08:02:20Z\"");

            store.saveNotification(Routes.notificationView("R-1", 1, NotificationKind.WINDOW, 1, 30)); // a copy
            store.saveNotification(Routes.notificationView("R-1", 1, NotificationKind.ARRIVED, 2, 200));

            assertThat(events.poll(10, TimeUnit.SECONDS)).isEqualTo("event:notification");
            assertThat(events.poll(10, TimeUnit.SECONDS)).as("the copy was not pushed")
                    .contains("\"kind\":\"ARRIVED\"");
        } finally {
            client.shutdownNow();
        }
    }

    @Test
    void theListenerStoresPlansProgressAndStopChangesAndSkipsRecordsItCouldNotRead() {
        double progressBefore = updates(RouteStore.PROGRESS_EVENT);
        double stopsBefore = updates(RouteStore.STOP_EVENT);
        double messagesBefore = updates(RouteStore.NOTIFICATION_EVENT);
        long timedBefore = meters.get(LiveMetrics.LATENCY).tag("since", "received").timer().count();

        listener.onPlan(new ConsumerRecord<>("route-plans", 0, 0, "R-9", Routes.plan("R-9")));
        listener.onProgress(List.of(
                new ConsumerRecord<>("route-progress", 0, 0, "R-9", Routes.progress("R-9", 30)),
                new ConsumerRecord<String, RouteProgress>("route-progress", 0, 1, "R-8", null),
                new ConsumerRecord<>("route-progress", 0, 2, "R-9", Routes.progress("R-9", 60)),
                new ConsumerRecord<>("route-progress", 0, 3, "R-9", Routes.progress("R-9", 45)))); // older
        listener.onStopEvent(new ConsumerRecord<>("stop-events", 0, 0, "R-9",
                Routes.stopEvent("R-9", 1, StopState.AT_STOP, 220)));
        listener.onNotification(new ConsumerRecord<>("notifications", 0, 0, "R-9",
                Routes.notification("R-9", 1, NotificationKind.ARRIVED, 2, 220)));
        listener.onPlan(new ConsumerRecord<String, RoutePlan>("route-plans", 0, 1, "R-8", null));
        listener.onStopEvent(new ConsumerRecord<String, StopEvent>("stop-events", 0, 1, "R-8", null));
        listener.onNotification(new ConsumerRecord<String, Notification>("notifications", 0, 1, "R-8", null));

        assertThat(store.route("R-9")).hasValueSatisfying(route -> {
            assertThat(route.plan().stops()).hasSize(2);
            assertThat(route.progress().distanceAlongM()).isEqualTo(600.0);
            assertThat(route.stops()).singleElement().extracting(StopStatus::state).isEqualTo("AT_STOP");
            assertThat(route.notifications()).singleElement().extracting(CustomerNotification::kind)
                    .isEqualTo("ARRIVED");
        });
        assertThat(store.route("R-8")).isEmpty();
        // Each newer update published to the map once, and each progress timed from its fix: two of R-9's three.
        assertThat(updates(RouteStore.PROGRESS_EVENT) - progressBefore).isEqualTo(2);
        assertThat(updates(RouteStore.STOP_EVENT) - stopsBefore).isEqualTo(1);
        assertThat(updates(RouteStore.NOTIFICATION_EVENT) - messagesBefore).isEqualTo(1);
        assertThat(meters.get(LiveMetrics.LATENCY).tag("since", "received").timer().count() - timedBefore)
                .isEqualTo(2);
    }

    private double updates(String event) {
        return meters.get(LiveMetrics.UPDATES).tag("event", event).counter().count();
    }

    private String get(String path) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri(path)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            return response.body();
        } finally {
            client.shutdownNow();
        }
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
