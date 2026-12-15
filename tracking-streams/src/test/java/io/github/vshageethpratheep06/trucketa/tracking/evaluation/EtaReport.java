package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.Sample;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.Training;
import io.github.vshageethpratheep06.trucketa.travel.DwellTotals;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;

/** The ETA evaluation as Markdown tables, with the setup that produced them. */
final class EtaReport {

    /** How far ahead of the truck's arrival an ETA was made. */
    record Horizon(String label, double fromMinutes, double toMinutes) {

        /** The samples taken this far ahead of the truck's real arrival. */
        List<Sample> of(List<Sample> samples) {
            return samples.stream().filter(sample -> within(sample.minutesAhead())).toList();
        }

        /** The samples in which ETA {@code eta} put the stop this far ahead. */
        List<Sample> predictedBy(List<Sample> samples, int eta) {
            return samples.stream().filter(sample -> within(sample.minutesPredicted()[eta])).toList();
        }

        private boolean within(double minutes) {
            return minutes > fromMinutes && minutes <= toMinutes;
        }
    }

    static final List<Horizon> HORIZONS = List.of(
            new Horizon("Up to 15 min ahead", 0, 15),
            new Horizon("15 to 30 min", 15, 30),
            new Horizon("Over 30 min", 30, Double.MAX_VALUE));
    private static final Horizon ALL = new Horizon("All", 0, Double.MAX_VALUE);

    private EtaReport() {
    }

    static double absolutePercentile(List<Sample> samples, int eta, double p) {
        return Scorecard.percentile(samples.stream().map(sample -> Math.abs(sample.errorSeconds()[eta])).toList(), p);
    }

    static double percentile(List<Sample> samples, int eta, double p) {
        return Scorecard.percentile(samples.stream().map(sample -> sample.errorSeconds()[eta]).toList(), p);
    }

    private static double mean(List<Sample> samples, ToDoubleFunction<Sample> value) {
        return samples.stream().mapToDouble(value).average().orElse(Double.NaN);
    }

    static String markdown(Conditions conditions, Traffic traffic, List<Training> training, TravelTimeModel model,
                           List<SimulatedRun> tests, List<Sample> samples) {
        long traversals = training.stream().mapToLong(trip -> trip.traversals().size()).sum();
        Map<String, Integer> perTileHour = new HashMap<>();
        training.forEach(trip -> trip.traversals()
                .forEach(t -> perTileHour.merge(t.tile().id() + "@" + t.bucket(), 1, Integer::sum)));
        long ownPace = perTileHour.values().stream().filter(n -> n >= TravelTimeModel.MIN_SAMPLES).count();
        double medianTripMinutes = Scorecard.percentile(tests.stream()
                .map(run -> Duration.between(run.uploads().getFirst().at(), run.uploads().getLast().at())
                        .toSeconds() / 60.0)
                .toList(), 50);
        long swappedTrips = tests.stream().filter(EtaEvaluationTest::swapped).count();
        DwellTotals trueDwells = training.stream().map(Training::trueDwells)
                .reduce(DwellTotals.NONE, DwellTotals::plus);
        List<Horizon> columns = new ArrayList<>(HORIZONS);
        columns.add(ALL);

        StringBuilder md = new StringBuilder();
        md.append("# ETAs on simulated ground truth\n\n");
        md.append(String.format(Locale.ROOT,
                "%,d trips over %d weeks built the travel-time model: %,d tile traversals, in %,d tiles with "
                        + "history of their own. Of the %,d tile-hours driven through, %,d (%.0f%%) had the %d "
                        + "traversals for a pace of their own; the rest took their tile's pace scaled to the hour, or "
                        + "the city's. Their stop events, from the production arrival detection, give %,d stop visits "
                        + "that took %.3f times their planned dwell (in truth %.3f). Then %d trips in the week after (median %.0f min "
                        + "each, %d stops; on %d of them the driver visited two stops in the other order), with an "
                        + "ETA of every stop still ahead taken once a minute: %,d ETAs. Seed %d.%n%n",
                training.size(), EtaEvaluationTest.TRAINING_DAYS / 7, traversals, model.tiles().size(),
                perTileHour.size(), ownPace, 100.0 * ownPace / perTileHour.size(), TravelTimeModel.MIN_SAMPLES,
                model.dwells().visits(), model.dwellFactor(), trueDwells.ratio(), tests.size(), medianTripMinutes, SimulatedRun.STOPS,
                swappedTrips, samples.size(), EtaEvaluationTest.SEED));

        md.append("Absolute error in minutes, median / p90, by how far ahead of the truck's arrival the ETA was "
                + "made:\n\n");
        table(md, columns, (horizon, eta) -> {
            List<Sample> ahead = horizon.of(samples);
            return String.format(Locale.ROOT, "%.1f / %.1f", absolutePercentile(ahead, eta, 50) / 60,
                    absolutePercentile(ahead, eta, 90) / 60);
        });

        md.append("\nBias in minutes: the median of actual minus predicted arrival, by how far ahead the ETA itself "
                + "put the stop. Above zero, trucks got there later than the ETA said:\n\n");
        table(md, columns, (horizon, eta) -> {
            List<Sample> said = horizon.predictedBy(samples, eta);
            return said.isEmpty() ? "-" : String.format(Locale.ROOT, "%+.1f (%,d)", percentile(said, eta, 50) / 60,
                    said.size());
        });

        md.append("\nThe same bias by how far ahead of the truck's real arrival the ETA was made, as the first table "
                + "groups them. Grouped that way, the trucks that ran late fill the far columns, so even an ETA "
                + "that is right on average looks late far ahead:\n\n");
        table(md, columns, (horizon, eta) -> String.format(Locale.ROOT, "%+.1f",
                percentile(horizon.of(samples), eta, 50) / 60));

        md.append("\nWhere the error comes from: the mean of actual minus predicted arrival in minutes, by how far ahead "
                + "the ETA put the stop, split into time at stops (the rest of the stop the truck was at, and the "
                + "stops on the way, against what the ETA counted for them) and the rest, driving:\n\n");
        md.append("| ETA | Part |");
        columns.forEach(h -> md.append(' ').append(h.label()).append(" |"));
        md.append("\n|---|---|");
        columns.forEach(h -> md.append("---:|"));
        md.append('\n');
        for (int eta : List.of(EtaEvaluationTest.NAIVE, EtaEvaluationTest.HISTORY_V1, EtaEvaluationTest.HISTORY)) {
            String name = shortName(eta);
            decomposition(md, columns, samples, eta, name, "all", sample -> sample.errorSeconds()[eta]);
            decomposition(md, columns, samples, eta, name, "time at stops",
                    sample -> sample.dwellSeconds() - sample.predictedDwellSeconds()[eta]);
            decomposition(md, columns, samples, eta, name, "driving",
                    sample -> sample.errorSeconds()[eta] - sample.dwellSeconds() + sample.predictedDwellSeconds()[eta]);
        }

        md.append("\nTrips the driver drove in the planned order, and trips with two stops swapped; all horizons:\n\n");
        md.append("| Trips | ETAs | History: error, median / p90 | History: bias | Naive: error, median / p90 "
                + "| Naive: bias |\n|---|---:|---:|---:|---:|---:|\n");
        for (boolean swapped : List.of(false, true)) {
            List<Sample> trips = samples.stream().filter(sample -> sample.swapped() == swapped).toList();
            md.append(String.format(Locale.ROOT, "| %s | %,d | %.1f / %.1f | %+.1f | %.1f / %.1f | %+.1f |%n",
                    swapped ? "Two stops swapped" : "In plan order", trips.size(),
                    absolutePercentile(trips, EtaEvaluationTest.HISTORY, 50) / 60,
                    absolutePercentile(trips, EtaEvaluationTest.HISTORY, 90) / 60,
                    percentile(trips, EtaEvaluationTest.HISTORY, 50) / 60,
                    absolutePercentile(trips, EtaEvaluationTest.NAIVE, 50) / 60,
                    absolutePercentile(trips, EtaEvaluationTest.NAIVE, 90) / 60,
                    percentile(trips, EtaEvaluationTest.NAIVE, 50) / 60));
        }

        md.append("\nETAs per column of the first table: ");
        md.append(String.join(", ", columns.stream()
                .map(h -> String.format(Locale.ROOT, "%s %,d", h.label().toLowerCase(Locale.ROOT),
                        h.of(samples).size()))
                .toList()));
        md.append(".\n\n");
        md.append("""
                The naive ETA divides the distance left by the truck's smoothed speed of progress, which leaves out \
                time stopped at red lights and in queues, and knows nothing of where or when traffic is slow. The \
                history ETA walks the rest of the path tile by tile at the pace trucks crossed each tile in that \
                hour, and scales it by how much slower or faster than that this truck has driven today. The naive \
                ETA adds each stop's planned dwell; the history ETA adds it times how much longer stops really \
                took, and first lets a truck parked at a stop finish its dwell there.

                """);
        md.append("Traffic: ").append(traffic).append('\n');
        md.append("Conditions: ").append(conditions).append('\n');
        return md.toString();
    }

    private static String shortName(int eta) {
        return switch (eta) {
            case EtaEvaluationTest.NAIVE -> "Naive";
            case EtaEvaluationTest.HISTORY -> "History (history-v2)";
            case EtaEvaluationTest.HISTORY_V1 -> "History-v1";
            default -> EtaEvaluationTest.ETAS.get(eta);
        };
    }

    private static void decomposition(StringBuilder md, List<Horizon> columns, List<Sample> samples, int eta,
                                      String name, String part, ToDoubleFunction<Sample> seconds) {
        md.append("| ").append(part.equals("all") ? name : "").append(" | ").append(part).append(" |");
        for (Horizon horizon : columns) {
            md.append(String.format(Locale.ROOT, " %+.2f |", mean(horizon.predictedBy(samples, eta), seconds) / 60));
        }
        md.append('\n');
    }

    private interface Cell {
        String format(Horizon horizon, int eta);
    }

    private static void table(StringBuilder md, List<Horizon> columns, Cell cell) {
        md.append("| ETA |");
        columns.forEach(h -> md.append(' ').append(h.label()).append(" |"));
        md.append("\n|---|");
        columns.forEach(h -> md.append("---:|"));
        md.append('\n');
        for (int eta = 0; eta < EtaEvaluationTest.ETAS.size(); eta++) {
            md.append("| ").append(EtaEvaluationTest.ETAS.get(eta)).append(" |");
            for (Horizon horizon : columns) {
                md.append(' ').append(cell.format(horizon, eta)).append(" |");
            }
            md.append('\n');
        }
    }
}
