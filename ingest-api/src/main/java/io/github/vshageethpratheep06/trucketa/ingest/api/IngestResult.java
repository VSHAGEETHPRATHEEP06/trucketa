package io.github.vshageethpratheep06.trucketa.ingest.api;

/** @param accepted fixes written to Kafka and acknowledged by every in-sync replica */
public record IngestResult(int accepted) {
}
