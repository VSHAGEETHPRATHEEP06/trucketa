package io.github.vshageethpratheep06.trucketa.notifier.topology;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import org.apache.kafka.common.metrics.Sensor;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;

import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.RouteNotifications;
import io.github.vshageethpratheep06.trucketa.notification.Notifier;

/**
 * Runs one of the notifier's rules on each record of a route, with the route's state from the shared store, and
 * sends the messages it calls for, with the input record's time (the device time of the update behind them). The
 * state is written only when a message is sent. Given a retention period, it also forgets, once an hour of stream
 * time, the routes that have had no message for that long.
 */
final class NotifyProcessor<V> implements FixedKeyProcessor<String, V, Notification> {

    static final String SENT_METRIC = "notifications-sent";

    private final String name;
    private final BiFunction<RouteNotifications, V, Notifier.Result> rule;
    private final Duration retention;
    private FixedKeyProcessorContext<String, Notification> context;
    private KeyValueStore<String, RouteNotifications> store;
    private Sensor sent;

    /** @param retention how long a quiet route is remembered, or null for a processor that leaves that to another */
    NotifyProcessor(String name, BiFunction<RouteNotifications, V, Notifier.Result> rule, Duration retention) {
        this.name = name;
        this.rule = rule;
        this.retention = retention;
    }

    @Override
    public void init(FixedKeyProcessorContext<String, Notification> context) {
        this.context = context;
        this.store = context.getStateStore(NotifierTopology.STORE);
        this.sent = context.metrics().addRateTotalSensor("processor-node", name, SENT_METRIC,
                Sensor.RecordingLevel.INFO);
        if (retention != null) {
            context.schedule(NotifierTopology.FORGET_EVERY, PunctuationType.STREAM_TIME, this::forgetQuietRoutes);
        }
    }

    @Override
    public void process(FixedKeyRecord<String, V> record) {
        if (record.key() == null || record.value() == null) {
            return;
        }
        Notifier.Result result = rule.apply(store.get(record.key()), record.value());
        if (result.notifications().isEmpty()) {
            return;
        }
        store.put(record.key(), result.state());
        for (Notification notification : result.notifications()) {
            context.forward(record.withValue(notification));
            sent.record();
        }
    }

    private void forgetQuietRoutes(long streamTime) {
        Instant now = Instant.ofEpochMilli(streamTime);
        List<String> quiet = new ArrayList<>();
        try (KeyValueIterator<String, RouteNotifications> routes = store.all()) {
            routes.forEachRemaining(route -> {
                if (Notifier.quietSince(route.value, now, retention)) {
                    quiet.add(route.key);
                }
            });
        }
        quiet.forEach(store::delete);
    }
}
