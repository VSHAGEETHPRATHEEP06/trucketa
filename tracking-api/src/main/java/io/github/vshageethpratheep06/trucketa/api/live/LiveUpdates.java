package io.github.vshageethpratheep06.trucketa.api.live;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.vshageethpratheep06.trucketa.api.RouteStore;
import io.github.vshageethpratheep06.trucketa.api.TrackingApiProperties;

/**
 * Pushes progress updates, stop statuses and messages to customers to browsers as Server-Sent Events. Updates
 * arrive through Redis pub/sub, so a browser connected to any API instance sees every update, whichever instance
 * consumed it from Kafka. The channel, {@code trucketa:live:<event>:<routeId>}, names the SSE event and the route.
 */
@Component
public class LiveUpdates implements MessageListener {

    /** {@code routeId == null} means every route. */
    private record Subscriber(String routeId, SseEmitter emitter) {
    }

    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private final long timeoutMillis;

    public LiveUpdates(TrackingApiProperties properties) {
        this.timeoutMillis = properties.sseTimeout().toMillis();
    }

    /** @param routeId one route, or {@code null} for every route */
    public SseEmitter subscribe(String routeId) {
        return register(routeId, new SseEmitter(timeoutMillis));
    }

    SseEmitter register(String routeId, SseEmitter emitter) {
        Subscriber subscriber = new Subscriber(routeId, emitter);
        subscribers.add(subscriber);
        emitter.onCompletion(() -> subscribers.remove(subscriber));
        emitter.onTimeout(() -> subscribers.remove(subscriber));
        emitter.onError(e -> subscribers.remove(subscriber));
        return emitter;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        String eventAndRoute = channel.substring(RouteStore.LIVE_CHANNEL_PREFIX.length());
        int colon = eventAndRoute.indexOf(':');
        if (colon > 0) {
            publish(eventAndRoute.substring(0, colon), eventAndRoute.substring(colon + 1),
                    new String(message.getBody(), StandardCharsets.UTF_8));
        }
    }

    void publish(String event, String routeId, String json) {
        for (Subscriber subscriber : subscribers) {
            if (subscriber.routeId() == null || subscriber.routeId().equals(routeId)) {
                try {
                    subscriber.emitter().send(SseEmitter.event().name(event).data(json, MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException e) {
                    subscribers.remove(subscriber); // the browser went away
                }
            }
        }
    }

    /**
     * Ends every stream when the application starts shutting down. Without this, graceful shutdown waits for
     * open streams (which last up to the SSE timeout) until its own timeout; with it, browsers reconnect at once,
     * behind a load balancer to an instance that is still running.
     */
    @EventListener(ContextClosedEvent.class)
    public void disconnectAll() {
        for (Subscriber subscriber : subscribers) {
            subscriber.emitter().complete();
        }
        subscribers.clear();
    }

    public int subscriberCount() {
        return subscribers.size();
    }
}
