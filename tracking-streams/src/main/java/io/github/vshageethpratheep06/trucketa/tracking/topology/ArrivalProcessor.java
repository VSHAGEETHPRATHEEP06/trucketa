package io.github.vshageethpratheep06.trucketa.tracking.topology;

import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;
import org.apache.kafka.streams.state.KeyValueStore;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RouteArrivals;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;

/**
 * Runs arrival detection on every fix of a planned route, in the order the fixes arrive, with the route's state
 * in a state store. Each stop event goes out with the device time of the fix that confirmed it as its record time.
 */
final class ArrivalProcessor implements FixedKeyProcessor<String, ArrivalProcessor.FixAndPlan, StopEvent> {

    record FixAndPlan(GpsPing fix, RoutePlan plan) {
    }

    private final ArrivalTracker tracker;
    private FixedKeyProcessorContext<String, StopEvent> context;
    private KeyValueStore<String, RouteArrivals> store;

    ArrivalProcessor(ArrivalTracker tracker) {
        this.tracker = tracker;
    }

    @Override
    public void init(FixedKeyProcessorContext<String, StopEvent> context) {
        this.context = context;
        this.store = context.getStateStore(TrackingTopology.ARRIVAL_STORE);
    }

    @Override
    public void process(FixedKeyRecord<String, FixAndPlan> record) {
        ArrivalTracker.Result result = tracker.accept(store.get(record.key()),
                ArrivalTracker.Fix.of(record.value().fix()), record.value().plan());
        store.put(record.key(), result.state());
        for (StopEvent event : result.events()) {
            context.forward(record.withValue(event).withTimestamp(event.getConfirmedTime().toEpochMilli()));
        }
    }
}
