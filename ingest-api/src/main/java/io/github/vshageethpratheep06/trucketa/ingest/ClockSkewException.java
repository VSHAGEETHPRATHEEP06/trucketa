package io.github.vshageethpratheep06.trucketa.ingest;

import java.time.Instant;

/** A fix whose device time is too far ahead of the server clock. */
public class ClockSkewException extends RuntimeException {

    public ClockSkewException(String pingId, Instant deviceTime, Instant receivedTime) {
        super("Ping %s has deviceTime %s, too far ahead of server time %s".formatted(pingId, deviceTime, receivedTime));
    }
}
