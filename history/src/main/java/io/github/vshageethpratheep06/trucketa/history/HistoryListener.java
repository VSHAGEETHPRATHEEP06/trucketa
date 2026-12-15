package io.github.vshageethpratheep06.trucketa.history;

import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.TrustedContracts;

/**
 * Copies fixes, stop events and, once a minute per route, the ETAs of route progress from Kafka into PostgreSQL, one
 * poll's batch per transaction. Offsets are committed
 * after the batch is stored, so a crash stores some of it again: the tables keep the first copy (at least once
 * from Kafka, once in the tables).
 */
@Component
class HistoryListener {

    private static final Logger log = LoggerFactory.getLogger(HistoryListener.class);

    private final FixHistory fixes;
    private final StopEventHistory stopEvents;
    private final EtaHistory etas;

    HistoryListener(FixHistory fixes, StopEventHistory stopEvents, EtaHistory etas) {
        TrustedContracts.install(); // before the listener containers create their Avro deserializers
        this.fixes = fixes;
        this.stopEvents = stopEvents;
        this.etas = etas;
    }

    @KafkaListener(id = "history-fixes", topics = "${trucketa.history.fixes-topic}", batch = "true")
    void onFixes(List<ConsumerRecord<String, GpsPing>> records) {
        fixes.save(readable(records));
    }

    @KafkaListener(id = "history-stop-events", topics = "${trucketa.history.stop-events-topic}", batch = "true")
    void onStopEvents(List<ConsumerRecord<String, StopEvent>> records) {
        stopEvents.save(readable(records));
    }

    @KafkaListener(id = "history-eta-snapshots", topics = "${trucketa.history.progress-topic}", batch = "true")
    void onProgress(List<ConsumerRecord<String, RouteProgress>> records) {
        etas.save(readable(records));
    }

    /** The records' values. A record that could not be deserialized has none: it is logged and skipped. */
    private static <T> List<T> readable(List<ConsumerRecord<String, T>> records) {
        List<T> values = new ArrayList<>(records.size());
        for (ConsumerRecord<String, T> record : records) {
            if (record.value() != null) {
                values.add(record.value());
            } else {
                log.warn("Skipped unreadable record {}-{}@{}", record.topic(), record.partition(), record.offset());
            }
        }
        return values;
    }
}
