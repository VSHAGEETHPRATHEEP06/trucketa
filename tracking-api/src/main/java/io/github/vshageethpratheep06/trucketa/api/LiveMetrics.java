package io.github.vshageethpratheep06.trucketa.api;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * What reaches the live map, and how long a fix takes to get there (ADR 0019). Timed from when the ingest API
 * received the fix, it measures the pipeline. Timed from the device clock, it is what a customer watching the map
 * sees, including any time the device held the fix before it could send it.
 */
@Component
class LiveMetrics {

    static final String UPDATES = "trucketa.live.updates";
    static final String LATENCY = "trucketa.live.latency";

    /** Histogram buckets, so a dashboard can take percentiles across instances. */
    private static final Duration[] BUCKETS = {Duration.ofMillis(50), Duration.ofMillis(100), Duration.ofMillis(250),
            Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(5),
            Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(5)};

    private final Clock clock;
    private final Map<String, Counter> updates;
    private final Timer sinceReceived;
    private final Timer sinceDevice;

    LiveMetrics(MeterRegistry meters, Clock clock) {
        this.clock = clock;
        this.updates = List.of(RouteStore.PROGRESS_EVENT, RouteStore.STOP_EVENT, RouteStore.NOTIFICATION_EVENT)
                .stream()
                .collect(Collectors.toUnmodifiableMap(Function.identity(), event -> Counter.builder(UPDATES)
                        .tag("event", event)
                        .description("Updates published to the live map: progress, stop changes and messages")
                        .register(meters)));
        this.sinceReceived = latency(meters, "received",
                "From the ingest API receiving a fix to its progress being published to the live map");
        this.sinceDevice = latency(meters, "device",
                "From a fix's device time to its progress being published to the live map, backlogs included");
    }

    private static Timer latency(MeterRegistry meters, String since, String description) {
        return Timer.builder(LATENCY)
                .tag("since", since)
                .description(description)
                .serviceLevelObjectives(BUCKETS)
                .register(meters);
    }

    /** A progress update was published: counts it and times it from its fix. */
    void progressPublished(RouteProgress progress) {
        Instant now = clock.instant();
        if (progress.getReceivedTime() != null) { // null in progress written before the field existed
            sinceReceived.record(Duration.between(progress.getReceivedTime(), now));
        }
        sinceDevice.record(Duration.between(progress.getDeviceTime(), now));
        updates.get(RouteStore.PROGRESS_EVENT).increment();
    }

    /** A stop change or a message to a customer was published. */
    void published(String event) {
        updates.get(event).increment();
    }
}
