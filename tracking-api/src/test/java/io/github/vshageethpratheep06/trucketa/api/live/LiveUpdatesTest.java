package io.github.vshageethpratheep06.trucketa.api.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.vshageethpratheep06.trucketa.api.RouteStore;
import io.github.vshageethpratheep06.trucketa.api.TrackingApiProperties;

class LiveUpdatesTest {

    private final LiveUpdates live = new LiveUpdates(new TrackingApiProperties(
            "route-plans", "route-progress", "stop-events", "notifications", Duration.ofHours(36),
            Duration.ofMinutes(30)));

    @Test
    void aRouteSubscriberGetsOnlyItsRoute() {
        Recording r1 = new Recording();
        live.register("R-1", r1);

        live.publish("progress", "R-1", "{\"routeId\":\"R-1\"}");
        live.publish("progress", "R-2", "{\"routeId\":\"R-2\"}");

        assertThat(r1.events).hasSize(1);
        assertThat(r1.events.getFirst()).contains("event:progress").contains("{\"routeId\":\"R-1\"}");
    }

    @Test
    void anAllRoutesSubscriberGetsEveryRoute() {
        Recording all = new Recording();
        live.register(null, all);

        live.publish("progress", "R-1", "{}");
        live.publish("progress", "R-2", "{}");

        assertThat(all.events).hasSize(2);
    }

    @Test
    void aRedisMessageIsRoutedByItsChannelWhichNamesTheEvent() {
        Recording r7 = new Recording();
        live.register("R-7", r7);

        String progressChannel = RouteStore.liveChannel(RouteStore.PROGRESS_EVENT, "R-7");
        live.onMessage(message(progressChannel, "{\"routeId\":\"R-7\"}"), null);
        live.onMessage(message(RouteStore.liveChannel(RouteStore.STOP_EVENT, "R-7"), "{\"stopId\":\"S1\"}"), null);
        live.onMessage(message(RouteStore.liveChannel(RouteStore.STOP_EVENT, "R-8"), "{\"stopId\":\"S1\"}"), null);

        assertThat(r7.events).satisfiesExactly(
                progress -> assertThat(progress).contains("event:progress").contains("{\"routeId\":\"R-7\"}"),
                stop -> assertThat(stop).contains("event:stop").contains("{\"stopId\":\"S1\"}"));
    }

    @Test
    void aBrowserThatWentAwayIsDropped() {
        live.register(null, new Broken());
        Recording healthy = new Recording();
        live.register(null, healthy);

        live.publish("progress", "R-1", "{}");
        live.publish("progress", "R-1", "{}");

        assertThat(live.subscriberCount()).isEqualTo(1);
        assertThat(healthy.events).hasSize(2);
    }

    @Test
    void shuttingDownEndsEveryStream() {
        Recording one = new Recording();
        Recording all = new Recording();
        live.register("R-1", one);
        live.register(null, all);

        live.disconnectAll();

        assertThat(one.completed).isTrue();
        assertThat(all.completed).isTrue();
        assertThat(live.subscriberCount()).isZero();
    }

    private static DefaultMessage message(String channel, String body) {
        return new DefaultMessage(channel.getBytes(StandardCharsets.UTF_8), body.getBytes(StandardCharsets.UTF_8));
    }

    /** Records each event as the text the browser would receive. */
    static final class Recording extends SseEmitter {
        final List<String> events = new CopyOnWriteArrayList<>();
        volatile boolean completed;

        @Override
        public void complete() {
            completed = true;
            super.complete();
        }

        @Override
        public void send(SseEventBuilder builder) {
            StringBuilder text = new StringBuilder();
            builder.build().forEach(part -> text.append(part.getData()));
            events.add(text.toString());
        }
    }

    static final class Broken extends SseEmitter {
        @Override
        public void send(SseEventBuilder builder) throws IOException {
            throw new IOException("Broken pipe");
        }
    }
}
