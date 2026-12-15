package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import static io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.COLOMBO;
import static io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.HISTORY;
import static io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.NAIVE;
import static io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.TRAINING_DAYS;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedRoute;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.Sample;
import io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.Trained;
import io.github.vshageethpratheep06.trucketa.travel.EtaErrors;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;

/**
 * Scores delivery windows on simulated ground truth (ADR 0017). The travel-time model is the one the ETA evaluation
 * builds from four weeks of training trips. In the week after, other trips are tracked with it, and how far their
 * ETAs missed calibrates the windows: split conformal prediction. In the week after that, new trips are tracked with
 * the calibrated model as tracking-streams tracks them, and every window, once a minute for every stop still ahead,
 * is checked against the real arrival. The same is then repeated over {@value #PAIRS} pairs of weeks, since one
 * week's coverage swings by a point or two. Writes {@code target/window-evaluation.md}; ADR 0017 quotes it.
 *
 * <p>Each kind of window is grouped by how far ahead its own point ETA put the stop: that is all a window can go by
 * when it is made, and what a customer reading it knows.
 */
class WindowEvaluationTest {

    static final int TRIPS_PER_DAY = 30;
    static final int DAYS = 7;
    /** After the ETA evaluation's trip numbers, so that these trips are new. */
    static final int FIRST_TRIP = 10_000;
    static final double COVERAGE = 0.9;
    static final long MIN_PREDICTIONS = 200;
    static final double FIXED_SECONDS = 15 * 60;
    /** Pairs of weeks to repeat the calibration over: calibrated on one week, tested on the next. */
    static final int PAIRS = 8;

    /** A kind of window: which ETA it is around, and where it starts and ends, in seconds from the real arrival. */
    record Method(String name, int eta, Function<Sample, double[]> window) {
    }

    /** A week of trips and the samples taken on them. */
    record Week(List<SimulatedRun> runs, List<Sample> samples) {
    }

    /** The ETA evaluation's model, with windows calibrated on a week of new trips as the nightly job would. */
    record Calibration(Trained trained, Week week, EtaWindows windows, TravelTimeModel model) {
    }

    /** Windows calibrated on week {@code week} and tested on the week after: the samples of that next week. */
    record Repeat(int week, long calibrationSwapped, long testSwapped, List<Sample> test) {
    }

    @Test
    void windowsAroundHistoryEtasHoldNineInTenArrivalsWhateverTheHorizon() throws IOException {
        Conditions conditions = Conditions.realistic().withResends(0);
        Traffic traffic = Traffic.city(SimulatedRun.DEPOT, COLOMBO);
        Calibration calibrated = calibrated(conditions, traffic);
        Trained trained = calibrated.trained();
        Week calibration = calibrated.week();
        List<Sample> past = calibration.samples();
        EtaWindows history = calibrated.windows();
        EtaWindows historyOverall = calibrate(new EtaErrors(0), past, HISTORY, s -> s.errorSeconds()[HISTORY]);
        EtaWindows naive = calibrate(new EtaErrors(), past, NAIVE, s -> s.errorSeconds()[NAIVE]);
        EtaWindows fastOverall = calibrate(new EtaErrors(0), past, HISTORY, Sample::fastErrorSeconds);
        EtaWindows slowOverall = calibrate(new EtaErrors(0), past, HISTORY, Sample::slowErrorSeconds);
        EtaWindows fast = calibrate(new EtaErrors(), past, HISTORY, Sample::fastErrorSeconds);
        EtaWindows slow = calibrate(new EtaErrors(), past, HISTORY, Sample::slowErrorSeconds);

        Week test = week(testTrips(conditions, traffic), calibrated.model(), trained);
        List<Sample> samples = test.samples();

        List<Method> methods = List.of(
                new Method("Naive ETA ± 15 min", NAIVE,
                        s -> window(s, -FIXED_SECONDS - err(s, NAIVE), FIXED_SECONDS - err(s, NAIVE))),
                new Method("Naive ETA, calibrated by horizon", NAIVE, s -> around(s, NAIVE, naive)),
                new Method("History ETA, one calibration for all horizons", HISTORY,
                        s -> around(s, HISTORY, historyOverall)),
                new Method("History ETA, tiles' p10 to p90 paces, one calibration for all horizons", HISTORY,
                        s -> quantiles(s, fastOverall, slowOverall)),
                new Method("History ETA, tiles' p10 to p90 paces, calibrated by horizon", HISTORY,
                        s -> quantiles(s, fast, slow)),
                new Method("**History ETA, calibrated by horizon (as tracking-streams runs it)**", HISTORY,
                        s -> new double[] {s.windowStartSeconds(), s.windowEndSeconds()}));
        Method chosen = methods.getLast();

        List<Repeat> repeats = repeats(conditions, traffic, trained);
        List<Sample> pooled = repeats.stream().flatMap(r -> r.test().stream()).toList();

        String report = markdown(conditions, trained, calibration, history, test, methods, repeats);
        Path file = Path.of("target", "window-evaluation.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, report);
        System.out.println(report);

        assertThat(samples).allMatch(s -> !Double.isNaN(s.windowStartSeconds()), "every history ETA has a window");
        assertThat(repeats.getFirst().test()).as("the first repeat is the pair above").hasSameSizeAs(samples);
        assertThat(coverage(pooled, chosen)).as("coverage, all weeks").isBetween(0.88, 0.92);
        assertThat(repeats).allSatisfy(r -> assertThat(coverage(r.test(), chosen)).as("coverage, week %d", r.week() + 1)
                .isBetween(0.86, 0.94));
        for (EtaReport.Horizon horizon : EtaReport.HORIZONS) {
            assertThat(coverage(horizon.predictedBy(pooled, HISTORY), chosen))
                    .as("coverage, all weeks, " + horizon.label()).isBetween(0.87, 0.93);
            List<Sample> said = horizon.predictedBy(samples, HISTORY);
            assertThat(width(said, chosen)).as("width, " + horizon.label())
                    .isLessThan(width(horizon.predictedBy(samples, NAIVE), methods.get(1)));
        }
    }

    /**
     * The calibration repeated week after week, as the nightly job would repeat it: calibrated on how far the ETAs of
     * one week of new trips missed, then tested on the next week's trips. The first repeat is the pair the rest of the
     * report is about.
     */
    private static List<Repeat> repeats(Conditions conditions, Traffic traffic, Trained trained) {
        int tripsPerWeek = DAYS * TRIPS_PER_DAY;
        List<List<SimulatedRun>> weeks = IntStream.rangeClosed(0, PAIRS)
                .mapToObj(k -> trips(FIRST_TRIP + k * tripsPerWeek, TRAINING_DAYS + k * DAYS, conditions, traffic))
                .toList();
        List<Repeat> repeats = new ArrayList<>();
        for (int k = 0; k < PAIRS; k++) {
            EtaWindows windows = calibrate(new EtaErrors(), week(weeks.get(k), trained.model(), trained).samples(),
                    HISTORY, s -> s.errorSeconds()[HISTORY]);
            Week next = week(weeks.get(k + 1), trained.model().withWindows(windows), trained);
            repeats.add(new Repeat(k, weeks.get(k).stream().filter(EtaEvaluationTest::swapped).count(),
                    next.runs().stream().filter(EtaEvaluationTest::swapped).count(), next.samples()));
        }
        return repeats;
    }

    /**
     * The ETA evaluation's model, and windows calibrated on how far its history ETAs missed on the week of trips
     * after its training weeks: split conformal prediction, by how far ahead each ETA put its stop.
     */
    static Calibration calibrated(Conditions conditions, Traffic traffic) {
        Trained trained = EtaEvaluationTest.train(conditions, traffic);
        Week week = week(trips(FIRST_TRIP, TRAINING_DAYS, conditions, traffic), trained.model(), trained);
        EtaWindows windows = calibrate(new EtaErrors(), week.samples(), HISTORY, s -> s.errorSeconds()[HISTORY]);
        return new Calibration(trained, week, windows, trained.model().withWindows(windows));
    }

    /** The trips of the week after the calibration week: those the windows are tested on. */
    static List<SimulatedRun> testTrips(Conditions conditions, Traffic traffic) {
        return testTrips(conditions, traffic, (seed, route) -> route);
    }

    /** The same trips, with {@code change} made to each route (given the trip's seed). */
    static List<SimulatedRun> testTrips(Conditions conditions, Traffic traffic,
                                        BiFunction<Long, SimulatedRoute, SimulatedRoute> change) {
        return weekTrips(1, conditions, traffic, change);
    }

    /** The trips of week {@code week} after the training weeks (0 is the calibration week), changed likewise. */
    static List<SimulatedRun> weekTrips(int week, Conditions conditions, Traffic traffic,
                                        BiFunction<Long, SimulatedRoute, SimulatedRoute> change) {
        return trips(FIRST_TRIP + week * DAYS * TRIPS_PER_DAY, TRAINING_DAYS + week * DAYS, conditions, traffic,
                change);
    }

    /** {@code DAYS} days of new trips from trip {@code first} and day {@code firstDay}. */
    private static List<SimulatedRun> trips(int first, int firstDay, Conditions conditions, Traffic traffic) {
        return trips(first, firstDay, conditions, traffic, (seed, route) -> route);
    }

    private static List<SimulatedRun> trips(int first, int firstDay, Conditions conditions, Traffic traffic,
                                            BiFunction<Long, SimulatedRoute, SimulatedRoute> change) {
        return IntStream.range(0, DAYS * TRIPS_PER_DAY).parallel()
                .mapToObj(i -> EtaEvaluationTest.trip(first + i, firstDay + i / TRIPS_PER_DAY, conditions, traffic,
                        change))
                .toList();
    }

    /** The trips tracked with {@code model}, and an ETA sample once a minute for every stop still ahead. */
    private static Week week(List<SimulatedRun> runs, TravelTimeModel model, Trained trained) {
        List<Sample> samples = runs.parallelStream()
                .flatMap(run -> EtaEvaluationTest.track(run, model, trained.withoutHours()).stream())
                .toList();
        return new Week(runs, samples);
    }

    /** Windows from how far the given errors missed, binned by how far ahead ETA {@code eta} put the stop. */
    private static EtaWindows calibrate(EtaErrors errors, List<Sample> samples, int eta,
                                        ToDoubleFunction<Sample> error) {
        samples.forEach(s -> errors.add(s.minutesPredicted()[eta] * 60, error.applyAsDouble(s)));
        return errors.windows(COVERAGE, MIN_PREDICTIONS);
    }

    private static double err(Sample s, int eta) {
        return s.errorSeconds()[eta];
    }

    /** The window of ETA {@code eta}, offset by its bin of {@code windows}. */
    private static double[] around(Sample s, int eta, EtaWindows windows) {
        EtaWindows.Bin bin = windows.bin(s.minutesPredicted()[eta] * 60);
        return window(s, bin.startSeconds() - err(s, eta), bin.endSeconds() - err(s, eta));
    }

    /**
     * From the ETA with every tile at its p10 pace, offset by how far those missed, to the ETA with every tile at its
     * p90 pace, offset likewise: conformalized quantiles, both ends binned by the history ETA's horizon.
     */
    private static double[] quantiles(Sample s, EtaWindows fast, EtaWindows slow) {
        double horizon = s.minutesPredicted()[HISTORY] * 60;
        return window(s, fast.bin(horizon).startSeconds() - s.fastErrorSeconds(),
                slow.bin(horizon).endSeconds() - s.slowErrorSeconds());
    }

    /** A window in seconds from the real arrival, which never starts before the moment it was made. */
    private static double[] window(Sample s, double start, double end) {
        double now = -s.minutesAhead() * 60;
        double from = Math.max(start, now);
        return new double[] {from, Math.max(from, end)};
    }

    static double coverage(List<Sample> samples, Method method) {
        return share(samples, method, w -> w[0] <= 0 && w[1] >= 0);
    }

    private static double share(List<Sample> samples, Method method, Predicate<double[]> test) {
        return samples.stream().map(method.window()).filter(test).count() / (double) samples.size();
    }

    /** Mean width in seconds. */
    static double width(List<Sample> samples, Method method) {
        return samples.stream().map(method.window()).mapToDouble(w -> w[1] - w[0]).average().orElse(Double.NaN);
    }

    private static String markdown(Conditions conditions, Trained trained, Week calibration, EtaWindows history,
                                   Week test, List<Method> methods, List<Repeat> repeats) {
        List<EtaReport.Horizon> columns = new ArrayList<>(EtaReport.HORIZONS);
        columns.add(new EtaReport.Horizon("All", 0, Double.MAX_VALUE));
        List<Sample> samples = test.samples();
        Method chosen = methods.getLast();

        StringBuilder md = new StringBuilder("# Delivery windows on simulated ground truth\n\n");
        md.append(String.format(Locale.ROOT,
                "The travel-time model comes from the ETA evaluation's %,d training trips (four weeks). The week "
                        + "after, %d new trips gave %,d ETAs to calibrate on: actual minus predicted arrival, binned by "
                        + "how far ahead the ETA put the stop, at least %d per bin. The week after that, %d more trips "
                        + "(%d with two stops swapped) were tracked with the calibrated model: %,d windows, one a "
                        + "minute for every stop still ahead, each checked against the real arrival. Target coverage "
                        + "%.0f%%, with at most %.0f%% of arrivals before the window and %.0f%% after it.%n%n",
                trained.training().size(), calibration.runs().size(), calibration.samples().size(), MIN_PREDICTIONS,
                test.runs().size(), test.runs().stream().filter(EtaEvaluationTest::swapped).count(), samples.size(),
                COVERAGE * 100, (1 - COVERAGE) * 50, (1 - COVERAGE) * 50));

        md.append("Share of arrivals inside the window, and its mean width in minutes, by how far ahead the window's "
                + "own ETA put the stop:\n\n| Window |");
        columns.forEach(c -> md.append(' ').append(c.label()).append(" |"));
        md.append("\n|---|").append("---:|".repeat(columns.size())).append('\n');
        for (Method method : methods) {
            md.append("| ").append(method.name()).append(" |");
            for (EtaReport.Horizon column : columns) {
                List<Sample> said = column.predictedBy(samples, method.eta());
                md.append(String.format(Locale.ROOT, " %.1f%% · %.1f |", coverage(said, method) * 100,
                        width(said, method) / 60));
            }
            md.append('\n');
        }

        md.append("\nThe windows tracking-streams gives, by the history ETA's horizon: how many there were, and the "
                + "shares of arrivals before and after them:\n\n| |");
        columns.forEach(c -> md.append(' ').append(c.label()).append(" |"));
        md.append("\n|---|").append("---:|".repeat(columns.size())).append('\n');
        row(md, "Windows", columns, column -> String.format(Locale.ROOT, "%,d",
                column.predictedBy(samples, HISTORY).size()));
        row(md, "Arrival before the window", columns, column -> String.format(Locale.ROOT, "%.1f%%",
                share(column.predictedBy(samples, HISTORY), chosen, w -> w[0] > 0) * 100));
        row(md, "Arrival after the window", columns, column -> String.format(Locale.ROOT, "%.1f%%",
                share(column.predictedBy(samples, HISTORY), chosen, w -> w[1] < 0) * 100));

        md.append("\nTrips the driver drove in the planned order, and trips with two stops swapped; the same windows, "
                + "all horizons:\n\n| Trips | Windows | Inside | Mean width, min |\n|---|---:|---:|---:|\n");
        for (boolean swapped : new boolean[] {false, true}) {
            List<Sample> trips = samples.stream().filter(s -> s.swapped() == swapped).toList();
            md.append(String.format(Locale.ROOT, "| %s | %,d | %.1f%% | %.1f |%n",
                    swapped ? "Two stops swapped" : "In plan order", trips.size(), coverage(trips, chosen) * 100,
                    width(trips, chosen) / 60));
        }

        md.append("\nThe calibration tracking-streams used: per bin of the history ETA's horizon, the ETAs behind it "
                + "and where a window starts and ends, in minutes from the ETA:\n\n"
                + "| From | ETAs | Start | End |\n|---:|---:|---:|---:|\n");
        for (EtaWindows.Bin bin : history.bins()) {
            md.append(String.format(Locale.ROOT, "| %d min | %,d | %+.1f | %+.1f |%n", bin.fromMinutes(),
                    bin.predictions(), bin.startSeconds() / 60, bin.endSeconds() / 60));
        }

        md.append(String.format(Locale.ROOT, "%nThe same calibration repeated week after week: calibrated on one week "
                + "of %d trips, tested on the next. The first row is the pair above. Share of arrivals inside the "
                + "window, by how far ahead the history ETA put the stop:%n%n| Calibrated on | Tested on "
                + "| Trips with two stops swapped | Windows | Up to 15 min | 15 to 30 min | Over 30 min | All "
                + "| Before | After | Mean width, min |%n|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|%n",
                DAYS * TRIPS_PER_DAY));
        List<Sample> pooled = new ArrayList<>();
        for (Repeat repeat : repeats) {
            pooled.addAll(repeat.test());
            md.append(String.format(Locale.ROOT, "| Week %d | Week %d | %d, %d | %,d |", repeat.week(),
                    repeat.week() + 1, repeat.calibrationSwapped(), repeat.testSwapped(), repeat.test().size()));
            repeatCells(md, repeat.test(), chosen);
        }
        md.append(String.format(Locale.ROOT, "| All %d test weeks | | %d | %,d |", repeats.size(),
                repeats.stream().mapToLong(Repeat::testSwapped).sum(), pooled.size()));
        repeatCells(md, pooled, chosen);
        Method fixed = methods.getFirst();
        md.append(String.format(Locale.ROOT, "%n%s, over the same %d test weeks: %.1f%% of arrivals inside, %.1f%% "
                        + "for stops more than 30 minutes ahead by the naive ETA, %.1f min wide on average.%n",
                fixed.name(), repeats.size(), coverage(pooled, fixed) * 100,
                coverage(EtaReport.HORIZONS.getLast().predictedBy(pooled, fixed.eta()), fixed) * 100,
                width(pooled, fixed) / 60));
        md.append("\nConditions: ").append(conditions).append('\n');
        return md.toString();
    }

    private static void repeatCells(StringBuilder md, List<Sample> samples, Method chosen) {
        for (EtaReport.Horizon horizon : EtaReport.HORIZONS) {
            md.append(String.format(Locale.ROOT, " %.1f%% |",
                    coverage(horizon.predictedBy(samples, HISTORY), chosen) * 100));
        }
        md.append(String.format(Locale.ROOT, " %.1f%% | %.1f%% | %.1f%% | %.1f |%n", coverage(samples, chosen) * 100,
                share(samples, chosen, w -> w[0] > 0) * 100, share(samples, chosen, w -> w[1] < 0) * 100,
                width(samples, chosen) / 60));
    }

    private static void row(StringBuilder md, String name, List<EtaReport.Horizon> columns,
                            Function<EtaReport.Horizon, String> cell) {
        md.append("| ").append(name).append(" |");
        columns.forEach(c -> md.append(' ').append(cell.apply(c)).append(" |"));
        md.append('\n');
    }
}
