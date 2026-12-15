package io.github.vshageethpratheep06.trucketa.ingest;

/** Kafka did not acknowledge the whole batch in time. The device should retry the batch. */
public class IngestUnavailableException extends RuntimeException {

    public IngestUnavailableException(Throwable cause) {
        super("Could not write the batch to Kafka", cause);
    }
}
