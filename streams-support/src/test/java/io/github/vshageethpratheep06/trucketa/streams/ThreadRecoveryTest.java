package io.github.vshageethpratheep06.trucketa.streams;

import static org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse.REPLACE_THREAD;
import static org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse.SHUTDOWN_CLIENT;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.kafka.common.errors.InvalidTxnStateException;
import org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse;
import org.junit.jupiter.api.Test;

class ThreadRecoveryTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T14:00:00Z"));
    private final ThreadRecovery recovery = new ThreadRecovery(3, Duration.ofMinutes(10), clock);
    private final Exception aborted = new InvalidTxnStateException("transaction aborted by the broker");

    @Test
    void replacesAFailedThreadUpToTheLimit() {
        assertThat(recovery.handle(aborted)).isEqualTo(REPLACE_THREAD);
        assertThat(recovery.handle(aborted)).isEqualTo(REPLACE_THREAD);
        assertThat(recovery.handle(aborted)).isEqualTo(REPLACE_THREAD);
    }

    @Test
    void shutsTheClientDownWhenThreadsKeepFailing() {
        for (int i = 0; i < 3; i++) {
            recovery.handle(aborted);
            clock.advance(Duration.ofSeconds(1));
        }

        assertThat(recovery.handle(aborted)).isEqualTo(SHUTDOWN_CLIENT);
    }

    @Test
    void failuresOlderThanTheWindowNoLongerCount() {
        for (int i = 0; i < 3; i++) {
            recovery.handle(aborted);
        }
        clock.advance(Duration.ofMinutes(10));

        assertThat(recovery.handle(aborted)).isEqualTo(REPLACE_THREAD);
    }

    @Test
    void aFailedGlobalThreadShutsTheClientDownAtOnceBecauseItCannotBeReplaced() throws InterruptedException {
        AtomicReference<StreamThreadExceptionResponse> response = new AtomicReference<>();
        Thread global = new Thread(() -> response.set(recovery.handle(aborted)),
                "trucketa-tracking-94ca6f8e-GlobalStreamThread");
        global.start();
        global.join();

        assertThat(response.get()).isEqualTo(SHUTDOWN_CLIENT);
        assertThat(recovery.handle(aborted)).as("a stream thread is still replaced").isEqualTo(REPLACE_THREAD);
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
