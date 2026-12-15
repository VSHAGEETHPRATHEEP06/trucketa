package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;
import io.github.vshageethpratheep06.trucketa.contracts.RouteArrivals;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Seeds;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedRoute;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Fix;
import io.github.vshageethpratheep06.trucketa.tracking.domain.HistoryEta;
import io.github.vshageethpratheep06.trucketa.tracking.domain.PositionTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ProgressTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.RouteGeometry;
import io.github.vshageethpratheep06.trucketa.travel.DwellTotals;
import io.github.vshageethpratheep06.trucketa.travel.HourBucket;
import io.github.vshageethpratheep06.trucketa.travel.Pace;
import io.github.vshageethpratheep06.trucketa.travel.PaceHistogram;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TimeRange;
import io.github.vshageethpratheep06.trucketa.travel.TrackPoint;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimes;
import io.github.vshageethpratheep06.trucketa.travel.Traversal;
import io.github.vshageethpratheep06.trucketa.travel.Traversals;

/**
 * Scores ETAs on simulated ground truth (ADR 0015 and ADR 0016). Four weeks of trips in {@link Traffic#city} traffic
 * build the travel-time model, as the nightly job builds it from the fix history: each trip's fixes go through the
 * production arrival detection, and its stop events give both the times at stops, which traversals leave out, and
 * how long the stops really took against the plan. The week after, other trips are tracked by the production
 * {@link ProgressTracker} with that model. Once a minute of each of those trips, every stop still ahead has each kind
 * of ETA compared with when the truck really got there. Writes {@code target/eta-evaluation.md}; ADR 0016 and
 * docs/architecture.md quote it.
 *
 * <p>Deterministic: every trip has a fixed seed and start time.
 */
class EtaEvaluationTest {

    static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");
    /** A Monday: training trips run on the 28 days from it, test trips on the 7 days after those. */
    static final LocalDate FIRST_DAY = LocalDate.of(2026, 11, 2);
    static final int TRAINING_DAYS = 28;
    static final int TEST_DAYS = 7;
    static final int TRAINING_TRIPS_PER_DAY = 30;
    static final int TEST_TRIPS_PER_DAY = 10;
    static final long SEED = 20_261_212L;
    static final Duration SAMPLE_EVERY = Duration.ofMinutes(1);

    /** The ETAs compared, in the order of {@link Sample#errorSeconds}. */
    static final List<String> ETAS = List.of(
            "Naive (naive-v1): distance left at the smoothed speed of progress, plus planned dwells",
            "History (history-v2, as tracking-streams runs it)",
            "... with planned dwells as planned",
            "... without the rest of the dwell where the truck is parked",
            "... with neither (history-v1)",
            "... without the pace factor",
            "... with tiles' paces over all hours instead of by hour");
    static final int NAIVE = 0;
    static final int HISTORY = 1;
    static final int HISTORY_V1 = 4;

    /**
     * One ETA of one stop, a given time before the truck got there. Per ETA: actual minus predicted arrival, how
     * far ahead the ETA put the stop, and how much time at stops it counted on the way. {@code dwellSeconds} is the
     * time the truck really spent at stops on the way: the rest of the stop it was at, and every stop before this
     * one. For delivery windows (ADR 0017): where the window that tracking-streams gave the history ETA started and
     * ended, from the actual arrival (NaN without one), and the errors of the history ETA with every tile at its p10
     * pace and at its p90 pace.
     */
    record Sample(boolean swapped, double minutesAhead, double[] errorSeconds, double[] minutesPredicted,
                  double dwellSeconds, double[] predictedDwellSeconds, double windowStartSeconds,
                  double windowEndSeconds, double fastErrorSeconds, double slowErrorSeconds) {
    }

    /** The travel-time model from the training trips, as the nightly job builds it, and what it was built from. */
    record Trained(List<Training> training, TravelTimeModel model, TravelTimes withoutHours) {
    }

    /**
     * What the nightly job takes from one training trip, and the simulator's truth about its stops to check the
     * detected dwells against.
     */
    record Training(List<Traversal> traversals, DwellTotals dwells, DwellTotals trueDwells) {
    }

    @Test
    void historyEtasBeatTheNaiveEtaAtEveryHorizonAndAreNotLateOnAverage() throws IOException {
        Conditions conditions = Conditions.realistic().withResends(0);
        Traffic traffic = Traffic.city(SimulatedRun.DEPOT, COLOMBO);
        int trainingTrips = TRAINING_DAYS * TRAINING_TRIPS_PER_DAY;
        Trained trained = train(conditions, traffic);
        List<Training> training = trained.training();
        TravelTimeModel model = trained.model();
        TravelTimes withoutHours = trained.withoutHours();

        List<SimulatedRun> tests = IntStream.range(0, TEST_DAYS * TEST_TRIPS_PER_DAY).parallel()
                .mapToObj(i -> trip(trainingTrips + i, TRAINING_DAYS + i / TEST_TRIPS_PER_DAY, conditions, traffic))
                .toList();
        List<Sample> samples = tests.parallelStream()
                .flatMap(run -> track(run, model, withoutHours).stream())
                .toList();

        String report = EtaReport.markdown(conditions, traffic, training, model, tests, samples);
        Path file = Path.of("target", "eta-evaluation.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, report);
        System.out.println(report);

        assertThat(model.hasDwellFactor()).isTrue();
        DwellTotals truth = training.stream().map(Training::trueDwells).reduce(DwellTotals.NONE, DwellTotals::plus);
        assertThat(model.dwellFactor()).as("how much longer stops took, from detected stop events against the truth")
                .isCloseTo(truth.ratio(), within(0.02));
        for (EtaReport.Horizon horizon : EtaReport.HORIZONS) {
            List<Sample> ahead = horizon.of(samples);
            assertThat(ahead).as(horizon.label()).hasSizeGreaterThan(1000);
            assertThat(EtaReport.absolutePercentile(ahead, HISTORY, 50)).as("median error, " + horizon.label())
                    .isLessThan(EtaReport.absolutePercentile(ahead, NAIVE, 50) / 2);
            assertThat(EtaReport.absolutePercentile(ahead, HISTORY, 90)).as("p90 error, " + horizon.label())
                    .isLessThan(EtaReport.absolutePercentile(ahead, NAIVE, 90));
            List<Sample> said = horizon.predictedBy(samples, HISTORY);
            assertThat(Math.abs(EtaReport.percentile(said, HISTORY, 50))).as("median bias, said " + horizon.label())
                    .isLessThan(30);
        }
    }

    /** Four weeks of training trips, and the model the nightly job would build from their history. */
    static Trained train(Conditions conditions, Traffic traffic) {
        List<Training> training = IntStream.range(0, TRAINING_DAYS * TRAINING_TRIPS_PER_DAY).parallel()
                .mapToObj(i -> training(trip(i, i / TRAINING_TRIPS_PER_DAY, conditions, traffic)))
                .toList();
        Map<Tile, PaceHistogram[]> histograms = histograms(training);
        DwellTotals dwells = training.stream().map(Training::dwells).reduce(DwellTotals.NONE, DwellTotals::plus);
        TravelTimeModel model = TravelTimeModel.build(histograms, dwells, COLOMBO, "evaluation",
                TravelTimeModel.MIN_SAMPLES);
        return new Trained(training, model, withoutHours(histograms, model.dwellFactor()));
    }

    /** Trip {@code number}, leaving the depot between 06:00 and 18:00 local time on day {@code day}. */
    static SimulatedRun trip(int number, int day, Conditions conditions, Traffic traffic) {
        return trip(number, day, conditions, traffic, (seed, route) -> route);
    }

    /** The same trip, with {@code change} made to its route, given the trip's seed to draw from if it needs to. */
    static SimulatedRun trip(int number, int day, Conditions conditions, Traffic traffic,
                             BiFunction<Long, SimulatedRoute, SimulatedRoute> change) {
        long seed = SEED + number;
        int minutes = new Random(Seeds.scramble(~seed)).nextInt(12 * 60);
        Instant start = FIRST_DAY.plusDays(day).atTime(6, 0).plusMinutes(minutes).atZone(COLOMBO).toInstant();
        return SimulatedRun.simulate(number, conditions, seed, start, traffic, route -> change.apply(seed, route));
    }

    /**
     * What the nightly job takes from a trip's history: its tile traversals, with the times at stops between the
     * stop events left out, and the time at each stop it departed from against the plan.
     */
    static Training training(SimulatedRun run) {
        List<StopEvent> events = stopEvents(run);
        List<TrackPoint> track = run.uploads().stream()
                .flatMap(upload -> upload.fixes().stream())
                .sorted(Comparator.comparing(Fix::deviceTime))
                .map(fix -> new TrackPoint(fix.deviceTime(), fix.lat(), fix.lon()))
                .toList();
        DwellTotals dwells = DwellTotals.NONE;
        for (StopEvent event : events) {
            if (event.getState() == StopState.DEPARTED && event.getPlannedDwellSeconds() != null
                    && event.getPlannedDwellSeconds() > 0) {
                dwells = dwells.plus(event.getDwellSeconds(), event.getPlannedDwellSeconds());
            }
        }
        DwellTotals truth = DwellTotals.NONE;
        for (SimulatedRun.Visit visit : run.visits()) {
            truth = truth.plus(Duration.between(visit.arrived(), visit.departed()).toMillis() / 1000.0,
                    SimulatedRun.PLANNED_DWELL.toSeconds());
        }
        return new Training(Traversals.of(track, stopTimes(events), COLOMBO), dwells, truth);
    }

    /** The trip's stop events from the production arrival detection, fed its fixes in the order they arrived. */
    static List<StopEvent> stopEvents(SimulatedRun run) {
        ArrivalTracker tracker = new ArrivalTracker(ArrivalTracker.Settings.defaults());
        RouteArrivals state = null;
        List<StopEvent> events = new ArrayList<>();
        for (SimulatedRun.Upload upload : run.uploads()) {
            for (Fix fix : upload.fixes()) {
                ArrivalTracker.Result result = tracker.accept(state, fix, run.plan());
                state = result.state();
                events.addAll(result.events());
            }
        }
        return events;
    }

    /** Each arrival to the departure after it at the same stop, as the job pairs them; open if there is none. */
    static List<TimeRange> stopTimes(List<StopEvent> events) {
        Map<String, Instant> arrived = new HashMap<>();
        List<TimeRange> ranges = new ArrayList<>();
        for (StopEvent event : events.stream().sorted(Comparator.comparing(StopEvent::getEventTime)).toList()) {
            if (event.getState() == StopState.AT_STOP) {
                arrived.put(event.getStopId(), event.getEventTime());
            } else if (event.getState() == StopState.DEPARTED && arrived.containsKey(event.getStopId())) {
                ranges.add(new TimeRange(arrived.remove(event.getStopId()), event.getEventTime()));
            }
        }
        arrived.values().forEach(from -> ranges.add(new TimeRange(from, Instant.MAX)));
        return ranges;
    }

    private static Map<Tile, PaceHistogram[]> histograms(List<Training> trips) {
        Map<Tile, PaceHistogram[]> histograms = new HashMap<>();
        for (Training trip : trips) {
            for (Traversal traversal : trip.traversals()) {
                histograms.computeIfAbsent(traversal.tile(), tile -> {
                    PaceHistogram[] hours = new PaceHistogram[HourBucket.COUNT];
                    Arrays.setAll(hours, b -> new PaceHistogram());
                    return hours;
                })[traversal.bucket()].add(traversal);
            }
        }
        return histograms;
    }

    /** The same history with no hour buckets: each tile with enough traversals at its pace over all hours. */
    private static TravelTimes withoutHours(Map<Tile, PaceHistogram[]> histograms, double dwellFactor) {
        Map<Tile, Pace> tiles = new HashMap<>();
        PaceHistogram city = new PaceHistogram();
        histograms.forEach((tile, hours) -> {
            PaceHistogram all = new PaceHistogram();
            Arrays.stream(hours).forEach(all::addAll);
            city.addAll(all);
            if (all.count() >= TravelTimeModel.MIN_SAMPLES) {
                tiles.put(tile, Pace.of(all, Pace.Source.TILE));
            }
        });
        Pace cityPace = Pace.of(city, Pace.Source.CITY);
        return new Variant(COLOMBO, "evaluation-without-hours", dwellFactor) {
            @Override
            public Pace pace(Tile tile, int bucket) {
                return tiles.getOrDefault(tile, cityPace);
            }
        };
    }

    /** The model with planned dwells taken as they are. */
    private static TravelTimes asPlanned(TravelTimes model) {
        return new Variant(model.zone(), model.version() + "-as-planned", 1) {
            @Override
            public Pace pace(Tile tile, int bucket) {
                return model.pace(tile, bucket);
            }
        };
    }

    /**
     * The model with every tile at its p10 pace ({@code slow} false) or its p90 pace: the ends of the interval ADR
     * 0010 first planned, the tiles' quantiles summed along the path.
     */
    private static TravelTimes atQuantile(TravelTimes model, boolean slow) {
        return new Variant(model.zone(), model.version() + (slow ? "-p90" : "-p10"), model.dwellFactor()) {
            @Override
            public Pace pace(Tile tile, int bucket) {
                Pace pace = model.pace(tile, bucket);
                double secondsPerKm = slow ? pace.p90SecondsPerKm() : pace.p10SecondsPerKm();
                return new Pace(secondsPerKm, secondsPerKm, secondsPerKm, secondsPerKm, pace.samples(),
                        pace.source());
            }
        };
    }

    /** Travel times for a variant of the history ETA, with a dwell factor of its own. */
    private abstract static class Variant implements TravelTimes {
        private final ZoneId zone;
        private final String version;
        private final double dwellFactor;

        Variant(ZoneId zone, String version, double dwellFactor) {
            this.zone = zone;
            this.version = version;
            this.dwellFactor = dwellFactor;
        }

        @Override
        public ZoneId zone() {
            return zone;
        }

        @Override
        public String version() {
            return version;
        }

        @Override
        public double dwellFactor() {
            return dwellFactor;
        }
    }

    /** Whether the driver visited two stops in the other order than planned. */
    static boolean swapped(SimulatedRun run) {
        return !run.route().visitOrder().equals(IntStream.range(0, run.route().plannedStops().size()).boxed().toList());
    }

    /** Feeds a trip's fixes through position and progress tracking, in the order they reached the platform. */
    static List<Sample> track(SimulatedRun run, TravelTimeModel model, TravelTimes withoutHours) {
        RouteGeometry path = RouteGeometry.of(run.plan());
        Map<String, SimulatedRun.Visit> visits = run.visits().stream()
                .collect(Collectors.toMap(SimulatedRun.Visit::stopId, visit -> visit));
        boolean swapped = swapped(run);
        List<Sample> samples = new ArrayList<>();
        RoutePosition position = null;
        RouteProgress progress = null;
        Instant nextSample = Instant.MIN;
        for (SimulatedRun.Upload upload : run.uploads()) {
            for (Fix fix : upload.fixes()) {
                position = PositionTracker.apply(position, ping(run, fix, upload.at()));
                RouteProgress next = ProgressTracker.update(progress, position, path, model);
                if (next == null) {
                    continue; // a late fix from a backlog
                }
                progress = next;
                Instant now = progress.getDeviceTime();
                if (now.isBefore(nextSample)) {
                    continue;
                }
                nextSample = now.plus(SAMPLE_EVERY);
                samples.addAll(sample(progress, path, model, withoutHours, run, visits, swapped));
            }
        }
        return samples;
    }

    private static List<Sample> sample(RouteProgress progress, RouteGeometry path, TravelTimeModel model,
                                       TravelTimes withoutHours, SimulatedRun run,
                                       Map<String, SimulatedRun.Visit> visits, boolean swapped) {
        Instant now = progress.getDeviceTime();
        double along = progress.getDistanceAlongM();
        double factor = HistoryEta.paceFactor(progress.getDrivenSeconds(), progress.getExpectedDrivenSeconds(),
                HistoryEta.PRIOR_SECONDS);
        TravelTimes asPlanned = asPlanned(model);
        double rest = ProgressTracker.restOfDwell(path, progress, model);
        double restAsPlanned = ProgressTracker.restOfDwell(path, progress, asPlanned);
        List<Instant> plannedDwells = HistoryEta.etas(path, along, now, restAsPlanned, asPlanned, factor);
        List<Instant> noRest = HistoryEta.etas(path, along, now, 0, model, factor);
        List<Instant> v1 = HistoryEta.etas(path, along, now, 0, asPlanned, factor);
        List<Instant> noFactor = HistoryEta.etas(path, along, now, rest, model, 1);
        List<Instant> noHours = HistoryEta.etas(path, along, now, rest, withoutHours, factor);
        List<Instant> fast = HistoryEta.etas(path, along, now, rest, atQuantile(model, false), factor);
        List<Instant> slow = HistoryEta.etas(path, along, now, rest, atQuantile(model, true), factor);
        double f = model.dwellFactor();

        // Where the truck really is: the rest of the stop it is parked at, if any.
        double dwellingNow = run.visits().stream()
                .filter(visit -> !visit.arrived().isAfter(now) && visit.departed().isAfter(now))
                .mapToDouble(visit -> seconds(now, visit.departed()))
                .sum();
        List<Sample> samples = new ArrayList<>();
        double plannedBefore = 0;
        for (int i = 0; i < progress.getStops().size(); i++) {
            StopProgress stop = progress.getStops().get(i);
            if (stop.getPassed()) {
                continue;
            }
            SimulatedRun.Visit visit = visits.get(stop.getStopId());
            if (visit != null && visit.arrived().isAfter(now)) {
                Instant actual = visit.arrived();
                double dwellOnTheWay = run.visits().stream()
                        .filter(other -> other.arrived().isAfter(now) && other.arrived().isBefore(actual))
                        .mapToDouble(other -> seconds(other.arrived(), other.departed()))
                        .sum();
                Instant[] predicted = {stop.getEta(), stop.getHistoryEta(), plannedDwells.get(i), noRest.get(i),
                        v1.get(i), noFactor.get(i), noHours.get(i)};
                double[] predictedDwell = {plannedBefore, rest + f * plannedBefore, restAsPlanned + plannedBefore,
                        f * plannedBefore, plannedBefore, rest + f * plannedBefore, rest + f * plannedBefore};
                double[] errors = new double[predicted.length];
                double[] ahead = new double[predicted.length];
                for (int e = 0; e < predicted.length; e++) {
                    errors[e] = seconds(predicted[e], actual);
                    ahead[e] = seconds(now, predicted[e]) / 60;
                }
                samples.add(new Sample(swapped, seconds(now, actual) / 60, errors, ahead,
                        dwellingNow + dwellOnTheWay, predictedDwell,
                        stop.getWindowStart() == null ? Double.NaN : seconds(actual, stop.getWindowStart()),
                        stop.getWindowEnd() == null ? Double.NaN : seconds(actual, stop.getWindowEnd()),
                        seconds(fast.get(i), actual), seconds(slow.get(i), actual)));
            }
            plannedBefore += path.stops().get(i).getPlannedDwellSeconds();
        }
        return samples;
    }

    private static double seconds(Instant from, Instant to) {
        return Duration.between(from, to).toMillis() / 1000.0;
    }

    static GpsPing ping(SimulatedRun run, Fix fix, Instant received) {
        return GpsPing.newBuilder()
                .setPingId(fix.pingId())
                .setRouteId(run.plan().getRouteId())
                .setTruckId(run.plan().getTruckId())
                .setDeviceTime(fix.deviceTime())
                .setReceivedTime(received)
                .setLat(fix.lat())
                .setLon(fix.lon())
                .setSpeedMps(fix.speedMps())
                .build();
    }
}
