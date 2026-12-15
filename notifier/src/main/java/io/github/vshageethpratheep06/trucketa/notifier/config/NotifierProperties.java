package io.github.vshageethpratheep06.trucketa.notifier.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import io.github.vshageethpratheep06.trucketa.notification.Notifier;
import io.github.vshageethpratheep06.trucketa.notifier.topology.NotifierTopics;

/**
 * Topic names, the notifier's settings, and how often a failed stream thread may be replaced. The topics are
 * created outside the apps (docker-compose locally, Terraform in AWS), so the apps need no admin rights on the
 * cluster.
 *
 * @param tolerance              how far the current window may reach outside the window told before the customer
 *                               is told again; the defaults of this and the next two are {@link
 *                               Notifier.Settings#defaults()}, the settings the evaluation scored (ADR 0018), and a
 *                               test keeps them equal
 * @param minInterval            the least device time between two windows told for the same stop
 * @param roundTo                windows are told rounded out to a multiple of this
 * @param retention              a route without a message for this long, in device time, is forgotten
 * @param firstStartLookback     how far back the very first start reads; later starts go on from their committed
 *                               offsets
 * @param maxThreadReplacements  failed stream threads replaced within {@code threadReplacementWindow} before the
 *                               client shuts down (see {@code ThreadRecovery})
 */
@ConfigurationProperties("trucketa.notifier")
public record NotifierProperties(
        @DefaultValue("route-progress") String routeProgressTopic,
        @DefaultValue("stop-events") String stopEventsTopic,
        @DefaultValue("notifications") String notificationsTopic,
        @DefaultValue("PT5M") Duration tolerance,
        @DefaultValue("PT5M") Duration minInterval,
        @DefaultValue("PT1M") Duration roundTo,
        @DefaultValue("PT36H") Duration retention,
        @DefaultValue("PT15M") Duration firstStartLookback,
        @DefaultValue("10") int maxThreadReplacements,
        @DefaultValue("PT10M") Duration threadReplacementWindow) {

    public NotifierTopics topics() {
        return new NotifierTopics(routeProgressTopic, stopEventsTopic, notificationsTopic);
    }

    public Notifier.Settings settings() {
        return new Notifier.Settings(tolerance, minInterval, roundTo);
    }
}
