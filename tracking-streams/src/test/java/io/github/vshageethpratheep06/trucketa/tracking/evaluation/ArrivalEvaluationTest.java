package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Fix;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Settings;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.Detectors.Alert;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.Detectors.Detector;

/**
 * Scores arrival detection on simulated ground truth (ADR 0009): the same trips under
 * {@link Conditions#realistic()} without resends (tracking-streams drops those before arrival detection, ADR 0013),
 * for the dwell rules that run in tracking-streams, for variations of them, and for geofences. Writes the table to
 * {@code target/arrival-evaluation.md}; docs/architecture.md quotes it.
 *
 * <p>Deterministic: every trip has a fixed seed, so the numbers change only when the rules or the conditions do.
 */
class ArrivalEvaluationTest {

    private static final int TRIPS = 300;
    private static final long SEED = 20_261_211L;
    private static final String DWELL_RULES = "Dwell rules (the defaults)";
    private static final String VARIANT = "... ";
    private static final String TIMED_GEOFENCE = "Geofence, 75 m, inside for 60 s";

    @Test
    void theDwellRulesRaiseATenthOfTheFalseArrivalsOfAnyGeofenceAndMissFewStops() throws IOException {
        Conditions conditions = Conditions.realistic().withResends(0);
        List<SimulatedRun> runs = IntStream.range(0, TRIPS).parallel()
                .mapToObj(i -> SimulatedRun.simulate(i, conditions, SEED + i))
                .toList();

        Settings defaults = Settings.defaults();
        List<Detectors.Named> geofences = List.of(
                Detectors.naiveGeofence(25),
                Detectors.naiveGeofence(50),
                Detectors.naiveGeofence(75),
                Detectors.naiveGeofence(100),
                Detectors.firstEntryGeofence(75),
                Detectors.geofenceWithTimer(75, Duration.ofSeconds(60)));
        List<Detectors.Named> dwellRules = List.of(
                Detectors.dwellRules(DWELL_RULES, defaults),
                Detectors.dwellRules(VARIANT + "without the longer dwell for a stop out of sequence",
                        variant(defaults, defaults.dwell(), defaults.dwell(), defaults.holdFor())),
                Detectors.dwellRules(VARIANT + "without holding fixes for a backlog",
                        variant(defaults, defaults.dwell(), defaults.outOfSequenceDwell(), Duration.ZERO)),
                Detectors.dwellRules(VARIANT + "with dwells of 30 s and 60 s",
                        variant(defaults, Duration.ofSeconds(30), Duration.ofSeconds(60), defaults.holdFor())),
                Detectors.dwellRules(VARIANT + "with dwells of 90 s and 180 s",
                        variant(defaults, Duration.ofSeconds(90), Duration.ofSeconds(180), defaults.holdFor())));
        List<Detectors.Named> detectors = new ArrayList<>(geofences);
        detectors.addAll(dwellRules);

        List<Scorecard> cards = detectors.parallelStream().map(detector -> score(detector, runs)).toList();
        String report = EvaluationReport.markdown(conditions, SEED, runs, cards);
        Path file = Path.of("target", "arrival-evaluation.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, report);
        System.out.println(report);

        Scorecard dwell = card(cards, DWELL_RULES);
        assertThat(dwell.visits).isEqualTo(TRIPS * SimulatedRun.STOPS);
        assertThat(dwell.falsePer100Stops()).as("false alerts per 100 stops").isLessThan(1.0);
        assertThat(dwell.missedShare()).as("share of stops missed").isLessThan(0.02);
        for (Detectors.Named geofence : geofences) {
            assertThat(dwell.falsePer100Stops()).as("false alerts against " + geofence.name())
                    .isLessThan(card(cards, geofence.name()).falsePer100Stops() / 10);
        }
        assertThat(dwell.missedShare()).as("missed against " + TIMED_GEOFENCE)
                .isLessThan(card(cards, TIMED_GEOFENCE).missedShare() / 5);
    }

    private static Scorecard score(Detectors.Named named, List<SimulatedRun> runs) {
        Scorecard card = new Scorecard(named.name());
        for (SimulatedRun run : runs) {
            Detector detector = named.forRoute().apply(run.plan());
            List<Scorecard.Sent> sent = new ArrayList<>();
            for (SimulatedRun.Upload upload : run.uploads()) {
                for (Fix fix : upload.fixes()) {
                    for (Alert alert : detector.accept(fix)) {
                        sent.add(new Scorecard.Sent(alert, upload.at()));
                    }
                }
            }
            card.score(run.visits(), sent);
        }
        return card;
    }

    private static Settings variant(Settings base, Duration dwell, Duration outOfSequenceDwell, Duration holdFor) {
        return new Settings(base.geofenceM(), base.approachM(), base.passedByM(), base.stoppedMps(),
                base.movingMps(), dwell, outOfSequenceDwell, base.minFixes(), base.jumpM(), base.departM(),
                base.departFixes(), base.gap(), holdFor, base.maxHeld());
    }

    private static Scorecard card(List<Scorecard> cards, String detector) {
        return cards.stream().filter(card -> card.detector.equals(detector)).findFirst().orElseThrow();
    }
}
