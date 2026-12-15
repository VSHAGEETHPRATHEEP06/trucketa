package io.github.vshageethpratheep06.trucketa.tracking.topology;

import java.time.Duration;

import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.utils.Bytes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Joined;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.KTable;
import org.apache.kafka.streams.kstream.Materialized;
import org.apache.kafka.streams.kstream.Named;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.Stores;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RouteArrivals;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.streams.AvroSerdes;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.PositionTracker;

/**
 * <pre>
 * gps-raw
 *    │  drop resent fixes
 *    ▼
 * fixes ────aggregate by event time──▶ position per route ──▶ route-positions (compacted)
 *    │                                       │
 *    │                route-plans (table) ──join──▶ progress + ETAs ──▶ route-progress (compacted)
 *    │                         │                   ▲
 *    │                         │     segment-travel-times (global table)
 *    │                         │
 *    └── every fix ─────────join──▶ arrival state machine ──▶ stop-events
 * </pre>
 *
 * <p>A fix that the device sent twice is dropped first (ADR 0013), so every later step sees each fix once.
 * Progress uses only the newest position; arrival detection sees every fix, late backlogs included, because a stop
 * the device reported late is still a stop (ADR 0009). Every topic is keyed by routeId with the same partition
 * count, so each route is handled by one task, in order, and the joins need no repartition (ADR 0004). Segment
 * travel times are keyed by map tile instead; every instance holds all of them, in a global table that progress
 * reads for history ETAs (ADR 0015).
 */
public final class TrackingTopology {

    public static final String FIX_ID_STORE = "fix-id-store";
    public static final String POSITION_STORE = "route-position-store";
    public static final String PLAN_STORE = "route-plan-store";
    public static final String PROGRESS_STORE = "route-progress-store";
    public static final String ARRIVAL_STORE = "route-arrival-store";
    public static final String TRAVEL_TIMES_STORE = "segment-travel-times-store";

    private TrackingTopology() {
    }

    /**
     * @param resendWindow a copy of a fix received within this time of another copy is dropped (ADR 0013)
     * @param arrivals     the thresholds of arrival detection
     */
    public static void define(StreamsBuilder builder, TrackingTopics topics, String schemaRegistryUrl,
                              Duration resendWindow, ArrivalTracker.Settings arrivals) {
        Serde<GpsPing> pingSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<RoutePosition> positionSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<RoutePlan> planSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<RouteProgress> progressSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<RouteArrivals> arrivalsSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<StopEvent> stopEventSerde = AvroSerdes.valueSerde(schemaRegistryUrl);
        Serde<SegmentTravelTimes> travelTimesSerde = AvroSerdes.valueSerde(schemaRegistryUrl);

        // Ids of the fixes received in the last resend window, at their receive time. Changelogged, so a restored
        // task still recognises a resend of a fix that it counted before the crash.
        builder.addStateStore(Stores.windowStoreBuilder(
                Stores.persistentWindowStore(FIX_ID_STORE, resendWindow, resendWindow, false),
                Serdes.String(), Serdes.Long()));

        KStream<String, GpsPing> pings = builder
                .stream(topics.gpsRaw(), Consumed.with(Serdes.String(), pingSerde)
                        .withTimestampExtractor(new DeviceTimeExtractor())
                        .withName("gps-raw-source"))
                .processValues(() -> new ResendFilter(resendWindow), Named.as(ResendFilter.NAME), FIX_ID_STORE);

        KStream<String, RoutePosition> positions = pings
                .groupByKey()
                .aggregate(
                        () -> null, // no position until the route's first fix
                        (routeId, ping, current) -> PositionTracker.apply(current, ping),
                        Named.as("track-position"),
                        // No record cache: each position goes on while its fix is processed, rather than when the
                        // cache is flushed at the next commit, so the fix's trace continues to route-positions and
                        // route-progress (ADR 0019). At one fix a second per route, the cache seldom merged anything.
                        Materialized.<String, RoutePosition, KeyValueStore<Bytes, byte[]>>as(POSITION_STORE)
                                .withKeySerde(Serdes.String())
                                .withValueSerde(positionSerde)
                                .withCachingDisabled())
                .toStream(Named.as("position-changes"));

        positions.to(topics.routePositions(),
                Produced.with(Serdes.String(), positionSerde).withName("route-positions-sink"));

        KTable<String, RoutePlan> plans = builder.table(topics.routePlans(),
                Consumed.with(Serdes.String(), planSerde).withName("route-plans-source"),
                Materialized.<String, RoutePlan, KeyValueStore<Bytes, byte[]>>as(PLAN_STORE)
                        .withKeySerde(Serdes.String())
                        .withValueSerde(planSerde));

        builder.addStateStore(Stores.keyValueStoreBuilder(
                Stores.persistentKeyValueStore(PROGRESS_STORE), Serdes.String(), progressSerde));

        // Read by ProgressProcessor through its store name; a global store needs no connecting to a processor.
        builder.globalTable(topics.segmentTravelTimes(),
                Consumed.with(Serdes.String(), travelTimesSerde).withName("segment-travel-times-source"),
                Materialized.<String, SegmentTravelTimes, KeyValueStore<Bytes, byte[]>>as(TRAVEL_TIMES_STORE)
                        .withKeySerde(Serdes.String())
                        .withValueSerde(travelTimesSerde));

        positions
                .join(plans, ProgressProcessor.PositionAndPlan::new,
                        Joined.with(Serdes.String(), positionSerde, planSerde).withName("with-plan"))
                .processValues(ProgressProcessor::new, Named.as("track-progress"), PROGRESS_STORE)
                .to(topics.routeProgress(),
                        Produced.with(Serdes.String(), progressSerde).withName("route-progress-sink"));

        builder.addStateStore(Stores.keyValueStoreBuilder(
                Stores.persistentKeyValueStore(ARRIVAL_STORE), Serdes.String(), arrivalsSerde));

        ArrivalTracker tracker = new ArrivalTracker(arrivals); // immutable, shared by every stream thread
        pings
                .join(plans, ArrivalProcessor.FixAndPlan::new,
                        Joined.with(Serdes.String(), pingSerde, planSerde).withName("fix-with-plan"))
                .processValues(() -> new ArrivalProcessor(tracker), Named.as("detect-arrivals"), ARRIVAL_STORE)
                .to(topics.stopEvents(),
                        Produced.with(Serdes.String(), stopEventSerde).withName("stop-events-sink"));
    }
}
