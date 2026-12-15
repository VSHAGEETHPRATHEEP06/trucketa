package io.github.vshageethpratheep06.trucketa.ingest;

/** A plan that passes field validation but is inconsistent as a whole. */
public class InvalidPlanException extends RuntimeException {

    public InvalidPlanException(String message) {
        super(message);
    }
}
