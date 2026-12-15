package io.github.vshageethpratheep06.trucketa.ingest;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Sends records and waits until Kafka has acknowledged every one of them, or fails the whole request. */
final class KafkaAcks {

    private KafkaAcks() {
    }

    static void sendAndAwait(Duration timeout, Supplier<CompletableFuture<?>[]> sends) {
        CompletableFuture<?>[] futures;
        try {
            // send() itself blocks while it fetches topic metadata, up to the producer's max.block.ms.
            futures = sends.get();
        } catch (org.apache.kafka.common.KafkaException | org.springframework.kafka.KafkaException e) {
            throw new IngestUnavailableException(e);
        }
        try {
            // Request threads are virtual threads, so waiting here is cheap.
            CompletableFuture.allOf(futures).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IngestUnavailableException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IngestUnavailableException(e);
        }
    }
}
