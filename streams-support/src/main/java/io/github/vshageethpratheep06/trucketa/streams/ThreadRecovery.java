package io.github.vshageethpratheep06.trucketa.streams;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

import org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What to do when a stream thread dies.
 *
 * <p>Under exactly-once a replacement thread is safe: it aborts the open transaction and resumes from the last
 * committed one, so nothing is lost or written twice. That covers the usual causes, such as a broker that
 * restarted or aborted a transaction while it was overloaded. Kafka Streams' default is to shut the whole client
 * down instead, which leaves the instance running but processing nothing.
 *
 * <p>A record that fails every time would kill each replacement too, so after {@code maxReplacements} within
 * {@code window} the client shuts down after all. The health check then reports DOWN, and the orchestrator
 * replaces the instance.
 *
 * <p>The thread that keeps global tables up to date cannot be replaced. When it fails, the client shuts down at
 * once. Kafka Streams would do that if asked to replace it, too, but version 4.4.0 then throws a
 * {@code ClassCastException} on the way.
 */
public final class ThreadRecovery implements StreamsUncaughtExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ThreadRecovery.class);
    /** Kafka Streams names the thread of the global tables {@code <client id>-GlobalStreamThread}. */
    static final String GLOBAL_THREAD_SUFFIX = "-GlobalStreamThread";

    private final int maxReplacements;
    private final Duration window;
    private final Clock clock;
    private final Deque<Instant> replacements = new ArrayDeque<>();

    public ThreadRecovery(int maxReplacements, Duration window, Clock clock) {
        this.maxReplacements = maxReplacements;
        this.window = window;
        this.clock = clock;
    }

    @Override
    public synchronized StreamThreadExceptionResponse handle(Throwable exception) {
        if (Thread.currentThread().getName().endsWith(GLOBAL_THREAD_SUFFIX)) {
            log.error("The global stream thread failed, and it cannot be replaced; shutting this instance's Streams "
                    + "client down", exception);
            return StreamThreadExceptionResponse.SHUTDOWN_CLIENT;
        }
        Instant now = clock.instant();
        while (!replacements.isEmpty() && !replacements.peekFirst().isAfter(now.minus(window))) {
            replacements.pollFirst();
        }
        if (replacements.size() >= maxReplacements) {
            log.error("Stream thread failed {} times within {}; shutting this instance's Streams client down",
                    replacements.size() + 1, window, exception);
            return StreamThreadExceptionResponse.SHUTDOWN_CLIENT;
        }
        replacements.addLast(now);
        log.warn("Stream thread failed; replacing it ({} of {} replacements allowed within {})",
                replacements.size(), maxReplacements, window, exception);
        return StreamThreadExceptionResponse.REPLACE_THREAD;
    }
}
