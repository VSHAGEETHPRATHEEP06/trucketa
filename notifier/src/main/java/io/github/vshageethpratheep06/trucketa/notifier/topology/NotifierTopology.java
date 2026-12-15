package io.github.vshageethpratheep06.trucketa.notifier.topology;

import java.time.Duration;

import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.AutoOffsetReset;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Named;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.state.Stores;

import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.RouteNotifications;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.notification.Notifier;
import io.github.vshageethpratheep06.trucketa.streams.AvroSerdes;

/**
 * <pre>
 * route-progress ──tell windows───┐
 *                                  ├─ route-notifications-store ──▶ notifications
 * stop-events ────tell arrivals───┘
 * </pre>
 *
 * <p>Both topics are keyed by routeId with the same partition count (ADR 0004), so a route's progress and its stop
 * events reach the same task, and the two processors share the route's state in one store. The rules are
 * {@link Notifier}'s; this class only connects them to Kafka. The state changes only when a message is sent. Once
 * an hour of stream time, which is device time, routes without a message for the retention period are forgotten.
 */
public final class NotifierTopology {

    public static final String STORE = "route-notifications-store";
    public static final String TELL_WINDOWS = "tell-windows";
    public static final String TELL_ARRIVALS = "tell-arrivals";
    /** How often, in stream time, routes quiet for the retention period are looked for. */
    static final Duration FORGET_EVERY = Duration.ofHours(1);

    private NotifierTopology() {
    }

    /**
     * @param retention          a route without a message for this long is forgotten
     * @param firstStartLookback how far back a first start reads each topic; later starts go on from their
     *                           committed offsets
     */
    public static void define(StreamsBuilder builder, NotifierTopics topics, String schemaRegistryUrl,
                              Notifier notifier, Duration retention, Duration firstStartLookback) {
        Serde<RouteProgress> progressSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<StopEvent> stopEventSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<RouteNotifications> stateSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<Notification> notificationSerde = AvroSerdes.valueSerde(schemaRegistryUrl);

        builder.addStateStore(Stores.keyValueStoreBuilder(
                Stores.persistentKeyValueStore(STORE), Serdes.String(), stateSerde));

        // A first start from the beginning would tell customers about a week of arrivals again.
        AutoOffsetReset firstStart = AutoOffsetReset.byDuration(firstStartLookback);
        KStream<String, Notification> windows = builder
                .stream(topics.routeProgress(), Consumed.with(Serdes.String(), progressSerde)
                        .withOffsetResetPolicy(firstStart)
                        .withName("route-progress-source"))
                .processValues(() -> new NotifyProcessor<>(TELL_WINDOWS, notifier::onProgress, retention),
                        Named.as(TELL_WINDOWS), STORE);
        KStream<String, Notification> arrivals = builder
                .stream(topics.stopEvents(), Consumed.with(Serdes.String(), stopEventSerde)
                        .withOffsetResetPolicy(firstStart)
                        .withName("stop-events-source"))
                .processValues(() -> new NotifyProcessor<>(TELL_ARRIVALS, notifier::onStopEvent, null),
                        Named.as(TELL_ARRIVALS), STORE);

        windows.merge(arrivals, Named.as("all-notifications"))
                .to(topics.notifications(),
                        Produced.with(Serdes.String(), notificationSerde).withName("notifications-sink"));
    }
}
