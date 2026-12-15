package io.github.vshageethpratheep06.trucketa.history;

import java.time.LocalDate;
import java.time.Period;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param progressTopic where tracking-streams writes each route's progress and ETAs, sampled into ETA snapshots
 * @param retention     how long fixes, stop events and ETA snapshots are kept, in UTC days of device time: with 14
 *                      days, today and the 14 days before it. A period, not a duration, because whole days are
 *                      dropped.
 */
@ConfigurationProperties("trucketa.history")
public record HistoryProperties(
        @DefaultValue("gps-raw") String fixesTopic,
        @DefaultValue("stop-events") String stopEventsTopic,
        @DefaultValue("route-progress") String progressTopic,
        @DefaultValue("P14D") Period retention) {

    /** The oldest day kept: older days are dropped, and an older fix is not stored. */
    public LocalDate firstDayKept(LocalDate today) {
        return today.minus(retention);
    }
}
