package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;

/** The evaluation as a Markdown table, with the setup that produced it. */
final class EvaluationReport {

    private EvaluationReport() {
    }

    static String markdown(Conditions conditions, long seed, List<SimulatedRun> runs, List<Scorecard> cards) {
        int visits = runs.stream().mapToInt(run -> run.visits().size()).sum();
        long fixes = runs.stream().mapToLong(SimulatedRun::fixCount).sum();
        long late = runs.stream().mapToLong(SimulatedRun::lateFixCount).sum();
        List<Integer> planned = IntStream.range(0, SimulatedRun.STOPS).boxed().toList();
        long swapped = runs.stream().filter(run -> !run.route().visitOrder().equals(planned)).count();

        StringBuilder md = new StringBuilder();
        md.append("# Arrival detection on simulated ground truth\n\n");
        md.append(String.format(Locale.ROOT,
                "%d trips of %d stops (%d deliveries); %,d fixes, %.1f%% of them uploaded late in a backlog; "
                        + "%d trips with two stops visited in swapped order. Seed %d.%n%n",
                runs.size(), SimulatedRun.STOPS, visits, fixes, 100.0 * late / fixes, swapped, seed));
        md.append("| Detector | False alerts per 100 stops | Truck not there | Repeats | Missed stops "
                + "| Alert delay, median / p90 | Arrival time error, median |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|\n");
        for (Scorecard card : cards) {
            md.append(String.format(Locale.ROOT, "| %s | %.1f | %d | %d | %.1f%% | %.0f s / %.0f s | %.0f s |%n",
                    card.detector, card.falsePer100Stops(), card.notThere, card.repeats, 100 * card.missedShare(),
                    Scorecard.percentile(card.delaySeconds, 50), Scorecard.percentile(card.delaySeconds, 90),
                    Scorecard.percentile(card.timeErrorSeconds, 50)));
        }
        md.append("""

                An alert is correct if it names a stop the truck really parked at, at most 60 s before it parked and \
                no later than it left. Every other alert is false: the truck was not there, or the alert repeats \
                one already made for the same visit. Alert delay runs from the moment the truck parked to the \
                arrival of the fix that triggered the alert. Arrival time error is the difference between the \
                arrival time the alert reports and the true one.

                """);
        md.append("Conditions: ").append(conditions).append('\n');
        return md.toString();
    }
}
