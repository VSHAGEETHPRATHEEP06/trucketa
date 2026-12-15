package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.vshageethpratheep06.trucketa.travel.DwellTotals;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.PaceHistogram;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;

/**
 * One run of the nightly job (ADR 0015 and ADR 0016):
 *
 * <ol>
 *   <li>Rolls up each day of the window that has not been rolled up since its late uploads were in: every route's
 *       fixes of the day, cut into tile traversals, summed into a pace histogram per tile and hour bucket; and the
 *       day's departures from stops, with their time at the stops and their planned dwell, added up.</li>
 *   <li>Deletes the summaries of days older than {@code keep}.</li>
 *   <li>Builds the model from the window's summaries, and publishes it.</li>
 * </ol>
 *
 * <p>Running it again rolls up nothing again, and publishes the same paces under a new version.
 */
@Component
class TravelTimesJob {

    private static final Logger log = LoggerFactory.getLogger(TravelTimesJob.class);

    /**
     * What a run did: the days it rolled up, the model it published, or {@code null} if there was none, and how the
     * ETAs of the recent days its windows were calibrated on did, or {@code null} without a model.
     */
    record Result(List<LocalDate> rolledUp, TravelTimeModel model, PastEtas.Scores etas) {
    }

    private final FixHistory history;
    private final DaySummaries summaries;
    private final PastEtas pastEtas;
    private final ModelPublisher publisher;
    private final TravelTimesProperties properties;

    TravelTimesJob(FixHistory history, DaySummaries summaries, PastEtas pastEtas, ModelPublisher publisher,
                   TravelTimesProperties properties) {
        this.history = history;
        this.summaries = summaries;
        this.pastEtas = pastEtas;
        this.publisher = publisher;
        this.properties = properties;
    }

    Result run(Instant now) {
        LocalDate today = LocalDate.ofInstant(now, properties.zone());
        List<LocalDate> days = properties.days(today);
        Map<LocalDate, DaySummaries.Rollup> rollups = summaries.rollups();
        List<LocalDate> rolledUp = new ArrayList<>();
        for (LocalDate day : days) {
            DaySummaries.Rollup previous = rollups.get(day);
            if (previous != null && properties.settled(day, previous.rolledUpAt())) {
                continue;
            }
            DaySummary summary = history.summarise(properties.start(day), properties.end(day));
            if (previous != null && summary.fixes() < previous.fixes()) {
                // A day's fixes only grow until the history service starts dropping them.
                log.warn("Kept the rollup of {} from {} fixes: the history has only {} of them now", day,
                        previous.fixes(), summary.fixes());
                continue;
            }
            summaries.replace(day, summary, now);
            rolledUp.add(day);
            if (summary.routes() > 0) {
                log.info("Rolled up {}{}: {} and {} from {} of {}", day, properties.settled(day, now) ? "" : " so far",
                        count(summary.traversals(), "tile traversal"), count(summary.dwells().visits(), "stop visit"),
                        count(summary.fixes(), "fix"), count(summary.routes(), "route"));
            }
        }
        if (rolledUp.size() > 1) {
            log.info("Rolled up {} from {} to {}", count(rolledUp.size(), "day"), rolledUp.getFirst(),
                    rolledUp.getLast());
        }
        int dropped = summaries.deleteBefore(properties.firstDayKept(today));
        if (dropped > 0) {
            log.info("Deleted the summaries of {} before {}", count(dropped, "day"), properties.firstDayKept(today));
        }

        Map<Tile, PaceHistogram[]> histograms = summaries.histograms(days.getFirst(), days.getLast());
        long traversals = histograms.values().stream().flatMap(Arrays::stream).mapToLong(PaceHistogram::count).sum();
        if (traversals == 0) {
            log.warn("No tile traversals from {} to {}: no model to publish", days.getFirst(), days.getLast());
            return new Result(rolledUp, null, null);
        }
        Instant builtAt = now.truncatedTo(ChronoUnit.MILLIS);
        DwellTotals dwells = summaries.dwells(days.getFirst(), days.getLast());
        PastEtas.Scores etas = scoreRecentEtas(today);
        EtaWindows windows = etas.errors().windows(properties.coverage(), properties.minPredictions());
        TravelTimeModel model = TravelTimeModel.build(histograms, dwells, properties.zone(), builtAt.toString(),
                properties.minSamples()).withWindows(windows);
        publisher.publish(ModelPublisher.records(model, builtAt));
        log.info("Published travel times {} to {}: {} from {} to {}, {} with paces of their own; {}; {}",
                model.version(), properties.topic(), count(traversals, "tile traversal"), days.getFirst(),
                days.getLast(), count(model.tiles().size(), "tile"), model.hasDwellFactor()
                        ? String.format(Locale.ROOT, "stops took %.2f times their planned dwell (%s)",
                                model.dwellFactor(), count(dwells.visits(), "stop visit"))
                        : "planned dwells as planned, from " + count(dwells.visits(), "stop visit") + " only",
                windows != null
                        ? "delivery windows from " + count(etas.errors().predictions(), "past ETA") + " in "
                                + count(windows.bins().size(), "horizon bin")
                        : "no delivery windows yet, from " + count(etas.errors().predictions(), "past ETA") + " only");
        return new Result(rolledUp, model, etas);
    }

    /** How the history ETAs of the calibration days did, and how the windows shown then did, which is logged. */
    private PastEtas.Scores scoreRecentEtas(LocalDate today) {
        List<LocalDate> recent = properties.calibrationDays(today);
        PastEtas.Scores etas = pastEtas.scores(properties.start(recent.getFirst()), properties.end(recent.getLast()));
        if (etas.windows() > 0) {
            log.info(String.format(Locale.ROOT, "Delivery windows shown from %s to %s: %.1f%% of %d held their "
                            + "arrival, which came before %.1f%% of them and after %.1f%% (meant to hold %.0f%%)",
                    recent.getFirst(),
                    recent.getLast(), 100 * etas.share(etas.windows() - etas.early() - etas.late()), etas.windows(),
                    100 * etas.share(etas.early()), 100 * etas.share(etas.late()), 100 * properties.coverage()));
        }
        return etas;
    }

    private static String count(long n, String thing) {
        return n + " " + (n == 1 ? thing : thing.endsWith("x") ? thing + "es" : thing + "s");
    }
}
