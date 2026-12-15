package io.github.vshageethpratheep06.trucketa.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.ingest.api.PingRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class PingPublisherTest {

    private static final Instant NOW = Instant.parse("2026-12-11T08:00:00Z");

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, GpsPing> kafka = mock(KafkaTemplate.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private PingPublisher publisher;

    @BeforeEach
    void setUp() {
        var properties = new IngestProperties("gps-raw", "route-plans", Duration.ofMinutes(2), Duration.ofSeconds(1));
        publisher = new PingPublisher(kafka, properties, Clock.fixed(NOW, ZoneOffset.UTC), meters);
    }

    @Test
    void keysEachFixByRouteAndStampsTheReceivedTime() {
        when(kafka.send(anyString(), anyString(), any(GpsPing.class)))
                .thenReturn(CompletableFuture.completedFuture((SendResult<String, GpsPing>) null));

        int written = publisher.publish(List.of(ping("p-1", NOW.minusSeconds(3))));

        ArgumentCaptor<GpsPing> value = ArgumentCaptor.forClass(GpsPing.class);
        verify(kafka).send(eq("gps-raw"), eq("R-1"), value.capture());
        assertThat(written).isEqualTo(1);
        assertThat(value.getValue().getDeviceTime()).isEqualTo(NOW.minusSeconds(3));
        assertThat(value.getValue().getReceivedTime()).isEqualTo(NOW);
        assertThat(fixesWritten()).isEqualTo(1);
    }

    @Test
    void rejectsTheWholeBatchIfAnyFixIsFromTheFuture() {
        var batch = List.of(ping("p-1", NOW), ping("p-2", NOW.plus(Duration.ofMinutes(5))));

        assertThatThrownBy(() -> publisher.publish(batch)).isInstanceOf(ClockSkewException.class);
        verifyNoInteractions(kafka);
        assertThat(fixesWritten()).isZero();
    }

    @Test
    void failsTheBatchWhenKafkaDoesNotAcknowledge() {
        when(kafka.send(anyString(), anyString(), any(GpsPing.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        assertThatThrownBy(() -> publisher.publish(List.of(ping("p-1", NOW))))
                .isInstanceOf(IngestUnavailableException.class);
        assertThat(fixesWritten()).isZero();
    }

    @Test
    void failsTheBatchWhenKafkaCannotBeReachedAtAll() {
        when(kafka.send(anyString(), anyString(), any(GpsPing.class)))
                .thenThrow(new org.apache.kafka.common.errors.TimeoutException("metadata not available after 5000 ms"));

        assertThatThrownBy(() -> publisher.publish(List.of(ping("p-1", NOW))))
                .isInstanceOf(IngestUnavailableException.class);
    }

    private static PingRequest ping(String pingId, Instant deviceTime) {
        return new PingRequest(pingId, "R-1", "T-1", deviceTime, 6.9271, 79.8612, 11.0, 90.0, 5.0);
    }

    private double fixesWritten() {
        return meters.get("trucketa.ingest.fixes").counter().count();
    }
}
