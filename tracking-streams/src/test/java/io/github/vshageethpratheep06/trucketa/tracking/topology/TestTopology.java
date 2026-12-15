package io.github.vshageethpratheep06.trucketa.tracking.topology;

import java.time.Duration;
import java.util.Properties;

import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;

import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;
import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.streams.AvroSerdes;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;

/** The real tracking topology with the default settings, run in memory: no broker, no Schema Registry. */
final class TestTopology implements AutoCloseable {

    static final Duration RESEND_WINDOW = Duration.ofMinutes(10);

    final TestInputTopic<String, GpsPing> gpsRaw;
    final TestInputTopic<String, RoutePlan> routePlans;
    final TestInputTopic<String, SegmentTravelTimes> segmentTravelTimes;
    final TestOutputTopic<String, RoutePosition> routePositions;
    final TestOutputTopic<String, RouteProgress> routeProgress;
    final TestOutputTopic<String, StopEvent> stopEvents;
    private final TopologyTestDriver driver;
    private final String scope;

    /** @param scope the application id and Schema Registry scope; unique per test class */
    TestTopology(String scope) {
        this.scope = scope;
        String registry = "mock://" + scope;
        StreamsBuilder builder = new StreamsBuilder();
        TrackingTopology.define(builder, TrackingTopics.defaults(), registry, RESEND_WINDOW,
                ArrivalTracker.Settings.defaults());

        Properties config = new Properties();
        config.put(StreamsConfig.APPLICATION_ID_CONFIG, scope);
        config.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "unused:9092");
        config.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0); // emit every update, not one per commit
        driver = new TopologyTestDriver(builder.build(), config);

        Serde<GpsPing> pingSerde = AvroSerdes.valueSerde(registry);
        Serde<RoutePlan> planSerde = AvroSerdes.valueSerde(registry);
        Serde<RoutePosition> positionSerde = AvroSerdes.valueSerde(registry);
        Serde<RouteProgress> progressSerde = AvroSerdes.valueSerde(registry);
        Serde<StopEvent> stopEventSerde = AvroSerdes.valueSerde(registry);
        Serde<SegmentTravelTimes> travelTimesSerde = AvroSerdes.valueSerde(registry);
        gpsRaw = driver.createInputTopic("gps-raw", new StringSerializer(), pingSerde.serializer());
        routePlans = driver.createInputTopic("route-plans", new StringSerializer(), planSerde.serializer());
        segmentTravelTimes = driver.createInputTopic("segment-travel-times", new StringSerializer(),
                travelTimesSerde.serializer());
        routePositions = driver.createOutputTopic("route-positions", new StringDeserializer(),
                positionSerde.deserializer());
        routeProgress = driver.createOutputTopic("route-progress", new StringDeserializer(),
                progressSerde.deserializer());
        stopEvents = driver.createOutputTopic("stop-events", new StringDeserializer(),
                stopEventSerde.deserializer());
    }

    /** Copies dropped as device resends, read from the Kafka Streams metric that production exports. */
    long resentFixesDropped() {
        return driver.metrics().entrySet().stream()
                .filter(metric -> metric.getKey().group().equals("stream-processor-node-metrics")
                        && metric.getKey().name().equals(ResendFilter.DROPPED_METRIC + "-total")
                        && ResendFilter.NAME.equals(metric.getKey().tags().get("processor-node-id")))
                .mapToLong(metric -> Math.round((Double) metric.getValue().metricValue()))
                .sum();
    }

    @Override
    public void close() {
        driver.close();
        MockSchemaRegistry.dropScope(scope);
    }
}
