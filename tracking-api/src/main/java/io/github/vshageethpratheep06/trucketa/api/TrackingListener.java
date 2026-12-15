package io.github.vshageethpratheep06.trucketa.api;

import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.github.vshageethpratheep06.trucketa.api.views.RouteViews;
import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.TrustedContracts;

/**
 * Copies plans, progress, stop changes and messages to customers from Kafka into Redis. Reads committed data only
 * (exactly-once upstream). Counts and times what is published to the live map.
 */
@Component
class TrackingListener {

    private static final Logger log = LoggerFactory.getLogger(TrackingListener.class);

    private final RouteStore store;
    private final LiveMetrics metrics;

    TrackingListener(RouteStore store, LiveMetrics metrics) {
        TrustedContracts.install(); // before the listener containers create their Avro deserializers
        this.store = store;
        this.metrics = metrics;
    }

    @KafkaListener(id = "tracking-api-plans", topics = "${trucketa.tracking-api.plans-topic}")
    void onPlan(ConsumerRecord<String, RoutePlan> record) {
        if (record.value() != null) {
            store.savePlan(RouteViews.of(record.value()));
        }
    }

    /**
     * A poll's progress updates go to Redis in one call (ADR 0021). A record that could not be deserialized has no
     * value: it is logged and skipped.
     */
    @KafkaListener(id = "tracking-api-progress", topics = "${trucketa.tracking-api.progress-topic}", batch = "true")
    void onProgress(List<ConsumerRecord<String, RouteProgress>> records) {
        List<RouteProgress> updates = new ArrayList<>(records.size());
        for (ConsumerRecord<String, RouteProgress> record : records) {
            if (record.value() != null) {
                updates.add(record.value());
            } else {
                log.warn("Skipped unreadable record {}-{}@{}", record.topic(), record.partition(), record.offset());
            }
        }
        List<Boolean> published = store.saveProgress(updates.stream().map(RouteViews::of).toList());
        for (int i = 0; i < updates.size(); i++) {
            if (published.get(i)) {
                metrics.progressPublished(updates.get(i));
            }
        }
    }

    @KafkaListener(id = "tracking-api-stops", topics = "${trucketa.tracking-api.stop-events-topic}")
    void onStopEvent(ConsumerRecord<String, StopEvent> record) {
        if (record.value() != null && store.saveStopChange(RouteViews.of(record.value()))) {
            metrics.published(RouteStore.STOP_EVENT);
        }
    }

    @KafkaListener(id = "tracking-api-notifications", topics = "${trucketa.tracking-api.notifications-topic}")
    void onNotification(ConsumerRecord<String, Notification> record) {
        if (record.value() != null && store.saveNotification(RouteViews.of(record.value()))) {
            metrics.published(RouteStore.NOTIFICATION_EVENT);
        }
    }
}
