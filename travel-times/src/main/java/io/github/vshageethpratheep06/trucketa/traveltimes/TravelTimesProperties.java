package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import io.github.vshageethpratheep06.trucketa.travel.EtaErrors;

/**
 * @param topic        where each build of the model is published: compacted, one partition (ADR 0015)
 * @param zone         local time, of the hour buckets and of the days rolled up
 * @param window       a model is built from this many days before today
 * @param keep         how long day summaries are kept: at least the window
 * @param minSamples   the traversals a tile needs, in an hour bucket or in all, for a pace of its own
 * @param settle       how long after a day ends its late uploads are waited for. A day rolled up sooner is rolled up
 *                     again on the next run.
 * @param includeToday for a demo: also roll up today so far, and build the model from it too. Today is rolled up
 *                     again on every run.
 * @param calibration   delivery windows are calibrated on the ETAs of this many days before today, as the history
 *                      service stored them (ADR 0017): at most its retention
 * @param coverage      the share of arrivals a delivery window is meant to hold
 * @param minPredictions past ETAs a horizon bin needs for a window of its own; a bin with fewer is pooled with the
 *                      next
 */
@ConfigurationProperties("trucketa.travel-times")
public record TravelTimesProperties(
        @DefaultValue("segment-travel-times") String topic,
        @DefaultValue("Asia/Colombo") ZoneId zone,
        @DefaultValue("P28D") Period window,
        @DefaultValue("P56D") Period keep,
        @DefaultValue("20") int minSamples,
        @DefaultValue("PT3H") Duration settle,
        @DefaultValue("false") boolean includeToday,
        @DefaultValue("P7D") Period calibration,
        @DefaultValue("0.9") double coverage,
        @DefaultValue("200") long minPredictions) {

    public TravelTimesProperties {
        LocalDate any = LocalDate.EPOCH;
        if (!any.plus(window).isAfter(any)) {
            throw new IllegalArgumentException("The window must be at least a day, not " + window);
        }
        if (any.plus(keep).isBefore(any.plus(window))) {
            throw new IllegalArgumentException("Day summaries must be kept (" + keep + ") at least as long as the "
                    + "window (" + window + ")");
        }
        if (minSamples < 1) {
            throw new IllegalArgumentException("A pace needs at least one traversal, not " + minSamples);
        }
        if (settle.isNegative()) {
            throw new IllegalArgumentException("settle cannot be negative: " + settle);
        }
        if (!any.plus(calibration).isAfter(any)) {
            throw new IllegalArgumentException("Windows must be calibrated on at least a day, not " + calibration);
        }
        if (!(coverage > 0 && coverage < 1)) {
            throw new IllegalArgumentException("Coverage must be between 0 and 1, not " + coverage);
        }
        if (minPredictions < EtaErrors.fewestPredictions(coverage)) {
            throw new IllegalArgumentException("A window of %s coverage needs at least %d predictions, not %d"
                    .formatted(coverage, EtaErrors.fewestPredictions(coverage), minPredictions));
        }
    }

    /** The days a model built on {@code today} is made of, oldest first. */
    public List<LocalDate> days(LocalDate today) {
        return today.minus(window).datesUntil(includeToday ? today.plusDays(1) : today).toList();
    }

    /** The days whose ETAs calibrate the windows of a model built on {@code today}, oldest first. */
    public List<LocalDate> calibrationDays(LocalDate today) {
        return today.minus(calibration).datesUntil(includeToday ? today.plusDays(1) : today).toList();
    }

    /** Whether a rollup of {@code day} made at {@code rolledUpAt} came after the day's late uploads. */
    public boolean settled(LocalDate day, Instant rolledUpAt) {
        return !rolledUpAt.isBefore(end(day).plus(settle));
    }

    /** The oldest day whose summary is kept. */
    public LocalDate firstDayKept(LocalDate today) {
        return today.minus(keep);
    }

    public Instant start(LocalDate day) {
        return day.atStartOfDay(zone).toInstant();
    }

    public Instant end(LocalDate day) {
        return start(day.plusDays(1));
    }
}
