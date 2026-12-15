package io.github.vshageethpratheep06.trucketa.ingest;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.TrustedContracts;
import io.github.vshageethpratheep06.trucketa.ingest.api.PingRequest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** Writes fixes to gps-raw, keyed by route so that every fix of a route lands on one partition, in order. */
@Service
public class PingPublisher {

    private final KafkaTemplate<String, GpsPing> kafka;
    private final IngestProperties properties;
    private final Clock clock;
    private final Counter written;

    public PingPublisher(KafkaTemplate<String, GpsPing> kafka, IngestProperties properties, Clock clock,
                         MeterRegistry meters) {
        TrustedContracts.install(); // before the template creates its Avro serializer on the first send
        this.kafka = kafka;
        this.properties = properties;
        this.clock = clock;
        this.written = Counter.builder("trucketa.ingest.fixes")
                .description("Fixes written to gps-raw and acknowledged by Kafka")
                .register(meters);
    }

    /** Returns the number of fixes written; throws if any of them could not be written. */
    public int publish(List<PingRequest> pings) {
        Instant receivedTime = clock.instant();
        pings.forEach(ping -> rejectIfFromTheFuture(ping, receivedTime));

        KafkaAcks.sendAndAwait(properties.sendTimeout(), () -> pings.stream()
                .map(ping -> kafka.send(properties.pingsTopic(), ping.routeId(), toAvro(ping, receivedTime)))
                .toArray(CompletableFuture[]::new));
        written.increment(pings.size());
        return pings.size();
    }

    private void rejectIfFromTheFuture(PingRequest ping, Instant receivedTime) {
        if (ping.deviceTime().isAfter(receivedTime.plus(properties.maxClockSkew()))) {
            throw new ClockSkewException(ping.pingId(), ping.deviceTime(), receivedTime);
        }
    }

    static GpsPing toAvro(PingRequest ping, Instant receivedTime) {
        return GpsPing.newBuilder()
                .setPingId(ping.pingId())
                .setRouteId(ping.routeId())
                .setTruckId(ping.truckId())
                .setDeviceTime(ping.deviceTime())
                .setReceivedTime(receivedTime)
                .setLat(ping.lat())
                .setLon(ping.lon())
                .setSpeedMps(ping.speedMps())
                .setHeadingDeg(ping.headingDeg())
                .setAccuracyM(ping.accuracyM())
                .build();
    }
}
