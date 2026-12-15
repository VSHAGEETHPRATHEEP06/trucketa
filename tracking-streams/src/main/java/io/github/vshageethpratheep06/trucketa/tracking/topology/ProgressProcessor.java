package io.github.vshageethpratheep06.trucketa.tracking.topology;

import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.TimestampedKeyValueStore;
import org.apache.kafka.streams.state.ValueAndTimestamp;

import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ProgressTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.RouteGeometry;

/**
 * Keeps the last progress of each route in a state store and emits the next one for every newer position, with
 * history ETAs once segment travel times have been published.
 */
final class ProgressProcessor implements FixedKeyProcessor<String, ProgressProcessor.PositionAndPlan, RouteProgress> {

    record PositionAndPlan(RoutePosition position, RoutePlan plan) {
    }

    /** Paths of the routes seen most recently, so each plan's path and tile stretches are worked out once. */
    static final int CACHED_PATHS = 1000;

    private FixedKeyProcessorContext<String, RouteProgress> context;
    private KeyValueStore<String, RouteProgress> store;
    private StoredTravelTimes travelTimes;
    private final Map<String, RouteGeometry> paths = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, RouteGeometry> eldest) {
            return size() > CACHED_PATHS;
        }
    };

    @Override
    public void init(FixedKeyProcessorContext<String, RouteProgress> context) {
        this.context = context;
        this.store = context.getStateStore(TrackingTopology.PROGRESS_STORE);
        TimestampedKeyValueStore<String, SegmentTravelTimes> segments =
                context.getStateStore(TrackingTopology.TRAVEL_TIMES_STORE);
        this.travelTimes = new StoredTravelTimes(segment -> {
            ValueAndTimestamp<SegmentTravelTimes> stored = segments.get(segment);
            return stored == null ? null : stored.value();
        });
    }

    @Override
    public void process(FixedKeyRecord<String, PositionAndPlan> record) {
        RoutePlan plan = record.value().plan();
        RouteGeometry path = paths.get(record.key());
        if (path == null || !path.plan().equals(plan)) {
            path = RouteGeometry.of(plan);
            paths.put(record.key(), path);
        }
        RouteProgress next = ProgressTracker.update(
                store.get(record.key()), record.value().position(), path, travelTimes.current());
        if (next != null) {
            store.put(record.key(), next);
            context.forward(record.withValue(next));
        }
    }
}
