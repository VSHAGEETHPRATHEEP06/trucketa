package io.github.vshageethpratheep06.trucketa.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class LiveMetricsTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    // Routes.progress(.., 60) has device time T0 + 60 s and was received 300 ms later; it is published at T0 + 62 s.
    private final LiveMetrics metrics = new LiveMetrics(meters,
            Clock.fixed(Routes.T0.plusSeconds(62), ZoneOffset.UTC));

    @Test
    void progressIsTimedFromWhenItsFixWasReceivedAndFromItsDeviceTime() {
        metrics.progressPublished(Routes.progress("R-1", 60));

        assertThat(latency("received").totalTime(TimeUnit.MILLISECONDS)).isEqualTo(1_700);
        assertThat(latency("device").totalTime(TimeUnit.MILLISECONDS)).isEqualTo(2_000);
        assertThat(updates(RouteStore.PROGRESS_EVENT)).isEqualTo(1);
    }

    @Test
    void progressWrittenBeforeTheReceiveTimeExistedIsTimedFromItsDeviceTimeOnly() {
        // Set in place: copying with newBuilder(..) would make Avro load RouteStatus, which needs TrustedContracts.
        RouteProgress older = Routes.progress("R-1", 60);
        older.setReceivedTime(null);

        metrics.progressPublished(older);

        assertThat(latency("received").count()).isZero();
        assertThat(latency("device").count()).isEqualTo(1);
    }

    @Test
    void stopChangesAndMessagesAreCountedByKind() {
        metrics.published(RouteStore.STOP_EVENT);
        metrics.published(RouteStore.NOTIFICATION_EVENT);
        metrics.published(RouteStore.NOTIFICATION_EVENT);

        assertThat(updates(RouteStore.STOP_EVENT)).isEqualTo(1);
        assertThat(updates(RouteStore.NOTIFICATION_EVENT)).isEqualTo(2);
        assertThat(updates(RouteStore.PROGRESS_EVENT)).isZero();
    }

    @Test
    void theLatencyHasBucketsFromFiftyMillisecondsToFiveMinutesForPercentilesAcrossInstances() {
        metrics.progressPublished(Routes.progress("R-1", 60));

        CountAtBucket[] buckets = latency("received").takeSnapshot().histogramCounts();

        assertThat(Arrays.stream(buckets).map(b -> b.bucket(TimeUnit.SECONDS)))
                .containsExactly(0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 30.0, 60.0, 300.0);
        assertThat(Arrays.stream(buckets).filter(b -> b.bucket(TimeUnit.SECONDS) == 1.0).findFirst())
                .hasValueSatisfying(b -> assertThat(b.count()).isZero());
        assertThat(Arrays.stream(buckets).filter(b -> b.bucket(TimeUnit.SECONDS) == 2.0).findFirst())
                .hasValueSatisfying(b -> assertThat(b.count()).isEqualTo(1));
    }

    private Timer latency(String since) {
        return meters.get(LiveMetrics.LATENCY).tag("since", since).timer();
    }

    private double updates(String event) {
        return meters.get(LiveMetrics.UPDATES).tag("event", event).counter().count();
    }
}
