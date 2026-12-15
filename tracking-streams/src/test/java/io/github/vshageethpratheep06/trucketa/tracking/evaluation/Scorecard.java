package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.vshageethpratheep06.trucketa.tracking.evaluation.Detectors.Alert;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.SimulatedRun.Visit;

/**
 * How one detector did against the truth.
 *
 * <p>An alert is <b>correct</b> if it names a stop the truck really parked at, and says so no more than
 * {@link #EARLY} before the truck parked and no later than when it left. Otherwise it is <b>false</b>: either the
 * truck was not there ({@code notThere}), or it repeats an alert already made for the same visit ({@code repeats}).
 * A visit without a correct alert is <b>missed</b>.
 */
final class Scorecard {

    static final Duration EARLY = Duration.ofSeconds(60);

    /** An alert, and when the platform could have sent it: when the fix that triggered it arrived. */
    record Sent(Alert alert, Instant at) {
    }

    final String detector;
    int visits;
    int alerts;
    int correct;
    int notThere;
    int repeats;
    int missed;
    final List<Double> delaySeconds = new ArrayList<>();
    final List<Double> timeErrorSeconds = new ArrayList<>();

    Scorecard(String detector) {
        this.detector = detector;
    }

    void score(List<Visit> truth, List<Sent> sent) {
        visits += truth.size();
        alerts += sent.size();
        Set<Visit> matched = new HashSet<>();
        for (Sent s : sent) {
            Alert alert = s.alert();
            Visit visit = truth.stream()
                    .filter(v -> v.stopId().equals(alert.stopId()))
                    .filter(v -> !alert.claimed().isBefore(v.arrived().minus(EARLY))
                            && !alert.claimed().isAfter(v.departed()))
                    .findFirst().orElse(null);
            if (visit == null) {
                notThere++;
            } else if (!matched.add(visit)) {
                repeats++;
            } else {
                correct++;
                delaySeconds.add(seconds(visit.arrived(), s.at()));
                timeErrorSeconds.add(Math.abs(seconds(visit.arrived(), alert.reported())));
            }
        }
        missed += truth.size() - matched.size();
    }

    int falseAlerts() {
        return notThere + repeats;
    }

    double falsePer100Stops() {
        return 100.0 * falseAlerts() / visits;
    }

    double missedShare() {
        return (double) missed / visits;
    }

    static double percentile(List<Double> values, double p) {
        if (values.isEmpty()) {
            return Double.NaN;
        }
        List<Double> sorted = values.stream().sorted().toList();
        return sorted.get((int) Math.min(sorted.size() - 1, Math.round(p / 100 * (sorted.size() - 1))));
    }

    private static double seconds(Instant from, Instant to) {
        return Duration.between(from, to).toMillis() / 1000.0;
    }
}
