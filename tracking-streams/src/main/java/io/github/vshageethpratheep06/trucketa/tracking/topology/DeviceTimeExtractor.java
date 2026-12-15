package io.github.vshageethpratheep06.trucketa.tracking.topology;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.streams.processor.TimestampExtractor;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;

/**
 * Makes the device clock the record timestamp, so windows, joins and grace periods in this topology run on
 * event time, not on when Kafka happened to receive the fix.
 */
public final class DeviceTimeExtractor implements TimestampExtractor {

    @Override
    public long extract(ConsumerRecord<Object, Object> record, long partitionTime) {
        if (record.value() instanceof GpsPing ping) {
            return ping.getDeviceTime().toEpochMilli();
        }
        return record.timestamp();
    }
}
