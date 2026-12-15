package io.github.vshageethpratheep06.trucketa.ingest;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import io.github.vshageethpratheep06.trucketa.contracts.LatLon;
import io.github.vshageethpratheep06.trucketa.contracts.PlannedStop;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.contracts.TrustedContracts;
import io.github.vshageethpratheep06.trucketa.ingest.api.RoutePlanRequest;

/** Writes a route's plan to the compacted route-plans topic, keyed by route. The newest plan wins. */
@Service
public class PlanPublisher {

    static final int DEFAULT_DWELL_SECONDS = 120;

    private final KafkaTemplate<String, RoutePlan> kafka;
    private final IngestProperties properties;

    public PlanPublisher(KafkaTemplate<String, RoutePlan> kafka, IngestProperties properties) {
        TrustedContracts.install();
        this.kafka = kafka;
        this.properties = properties;
    }

    public void publish(RoutePlanRequest plan) {
        rejectInconsistent(plan);
        RoutePlan avro = toAvro(plan);
        KafkaAcks.sendAndAwait(properties.sendTimeout(),
                () -> new CompletableFuture<?>[] {kafka.send(properties.plansTopic(), plan.routeId(), avro)});
    }

    private static void rejectInconsistent(RoutePlanRequest plan) {
        Set<String> ids = new HashSet<>();
        Set<Integer> sequences = new HashSet<>();
        for (RoutePlanRequest.Stop stop : plan.stops()) {
            if (!ids.add(stop.stopId())) {
                throw new InvalidPlanException("Stop id %s appears twice".formatted(stop.stopId()));
            }
            if (!sequences.add(stop.sequence())) {
                throw new InvalidPlanException("Sequence %d appears twice".formatted(stop.sequence()));
            }
        }
    }

    static RoutePlan toAvro(RoutePlanRequest plan) {
        List<PlannedStop> stops = plan.stops().stream()
                .map(stop -> PlannedStop.newBuilder()
                        .setStopId(stop.stopId())
                        .setSequence(stop.sequence())
                        .setLocation(new LatLon(stop.lat(), stop.lon()))
                        .setPlannedDwellSeconds(Objects.requireNonNullElse(stop.plannedDwellSeconds(), DEFAULT_DWELL_SECONDS))
                        .build())
                .toList();
        return RoutePlan.newBuilder()
                .setRouteId(plan.routeId())
                .setTruckId(plan.truckId())
                .setVersion(Objects.requireNonNullElse(plan.version(), 1))
                .setServiceDate(plan.serviceDate())
                .setDepot(new LatLon(plan.depot().lat(), plan.depot().lon()))
                .setStops(stops)
                .setReturnsToDepot(Objects.requireNonNullElse(plan.returnsToDepot(), true))
                .setPlannedSpeedMps(plan.plannedSpeedMps())
                .build();
    }
}
