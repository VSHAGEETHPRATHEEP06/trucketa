package io.github.vshageethpratheep06.trucketa.tracking.topology;

import java.time.Duration;

import org.apache.kafka.common.metrics.Sensor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;
import org.apache.kafka.streams.state.WindowStore;
import org.apache.kafka.streams.state.WindowStoreIterator;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;

/**
 * Drops device resends (ADR 0013). A device that misses the acknowledgement of an upload sends the same fixes
 * again, so {@code gps-raw} can hold a fix twice. A copy is a fix from the same truck, with the same
 * {@code pingId} and the same device time, received within {@code window} of another copy. The device time guards
 * against a device that reuses ids, for example after a restart.
 *
 * <p>The window runs on the time the ingest API received each copy, not on device time: a backlog fix taken half
 * an hour ago and resent a minute later is a resend a minute old. Each copy dropped is counted in the Kafka Streams
 * metric {@code resent-fixes-dropped-total}.
 */
final class ResendFilter implements FixedKeyProcessor<String, GpsPing, GpsPing> {

    static final String NAME = "drop-resent-fixes";
    static final String DROPPED_METRIC = "resent-fixes-dropped";

    private final long windowMs;
    private FixedKeyProcessorContext<String, GpsPing> context;
    /** truckId/pingId → device time, at the time each fix was received. */
    private WindowStore<String, Long> received;
    private Sensor dropped;

    ResendFilter(Duration window) {
        this.windowMs = window.toMillis();
    }

    @Override
    public void init(FixedKeyProcessorContext<String, GpsPing> context) {
        this.context = context;
        this.received = context.getStateStore(TrackingTopology.FIX_ID_STORE);
        // Per stream thread; Spring Boot binds it to Micrometer with the built-in Streams metrics.
        this.dropped = context.metrics().addRateTotalSensor("processor-node", NAME, DROPPED_METRIC,
                Sensor.RecordingLevel.INFO);
    }

    @Override
    public void process(FixedKeyRecord<String, GpsPing> record) {
        GpsPing fix = record.value();
        String id = fix.getTruckId() + "/" + fix.getPingId();
        long deviceTime = fix.getDeviceTime().toEpochMilli();
        long receivedAt = fix.getReceivedTime().toEpochMilli();
        if (receivedBefore(id, deviceTime, receivedAt)) {
            dropped.record();
            return;
        }
        received.put(id, deviceTime, receivedAt);
        context.forward(record);
    }

    private boolean receivedBefore(String id, long deviceTime, long receivedAt) {
        try (WindowStoreIterator<Long> copies = received.fetch(id, receivedAt - windowMs, receivedAt + windowMs)) {
            while (copies.hasNext()) {
                if (copies.next().value == deviceTime) {
                    return true;
                }
            }
            return false;
        }
    }
}
