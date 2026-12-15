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

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import io.github.vshageethpratheep06.trucketa.contracts.RoutePlan;
import io.github.vshageethpratheep06.trucketa.ingest.api.RoutePlanRequest;
import io.github.vshageethpratheep06.trucketa.ingest.api.RoutePlanRequest.Point;
import io.github.vshageethpratheep06.trucketa.ingest.api.RoutePlanRequest.Stop;

class PlanPublisherTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, RoutePlan> kafka = mock(KafkaTemplate.class);
    private final PlanPublisher publisher = new PlanPublisher(kafka,
            new IngestProperties("gps-raw", "route-plans", Duration.ofMinutes(2), Duration.ofSeconds(1)));

    @Test
    void writesThePlanKeyedByRouteWithDefaultsFilledIn() {
        when(kafka.send(anyString(), anyString(), any(RoutePlan.class)))
                .thenReturn(CompletableFuture.completedFuture((SendResult<String, RoutePlan>) null));

        publisher.publish(plan(new Stop("S1", 1, 6.93, 79.86, null)));

        ArgumentCaptor<RoutePlan> value = ArgumentCaptor.forClass(RoutePlan.class);
        verify(kafka).send(eq("route-plans"), eq("R-1"), value.capture());
        assertThat(value.getValue().getVersion()).isEqualTo(1);
        assertThat(value.getValue().getReturnsToDepot()).isTrue();
        assertThat(value.getValue().getStops().getFirst().getPlannedDwellSeconds())
                .isEqualTo(PlanPublisher.DEFAULT_DWELL_SECONDS);
    }

    @Test
    void rejectsAStopIdUsedTwice() {
        var plan = plan(new Stop("S1", 1, 6.93, 79.86, 60), new Stop("S1", 2, 6.94, 79.87, 60));

        assertThatThrownBy(() -> publisher.publish(plan)).isInstanceOf(InvalidPlanException.class);
        verifyNoInteractions(kafka);
    }

    @Test
    void rejectsASequenceUsedTwice() {
        var plan = plan(new Stop("S1", 1, 6.93, 79.86, 60), new Stop("S2", 1, 6.94, 79.87, 60));

        assertThatThrownBy(() -> publisher.publish(plan)).isInstanceOf(InvalidPlanException.class);
    }

    private static RoutePlanRequest plan(Stop... stops) {
        return new RoutePlanRequest("R-1", "T-1", null, LocalDate.of(2026, 12, 11),
                new Point(6.9271, 79.8612), List.of(stops), null, 11.1);
    }
}
