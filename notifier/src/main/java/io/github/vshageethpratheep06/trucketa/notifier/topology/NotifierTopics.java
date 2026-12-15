package io.github.vshageethpratheep06.trucketa.notifier.topology;

/**
 * What the notifier reads, both keyed by routeId with the same partition count (ADR 0004), and what it writes,
 * keyed likewise.
 */
public record NotifierTopics(String routeProgress, String stopEvents, String notifications) {

    public static NotifierTopics defaults() {
        return new NotifierTopics("route-progress", "stop-events", "notifications");
    }
}
