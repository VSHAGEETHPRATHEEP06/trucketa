package io.github.vshageethpratheep06.trucketa.tracking.evaluation;

import static io.github.vshageethpratheep06.trucketa.tracking.evaluation.EtaEvaluationTest.COLOMBO;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.RouteArrivals;
import io.github.vshageethpratheep06.trucketa.contracts.RouteNotifications;
import io.github.vshageethpratheep06.trucketa.contracts.RoutePosition;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.notification.Notifier;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Conditions;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Seeds;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedRoute;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ArrivalTracker.Fix;
import io.github.vshageethpratheep06.trucketa.tracking.domain.PositionTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.ProgressTracker;
import io.github.vshageethpratheep06.trucketa.tracking.domain.RouteGeometry;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;

/**
 * Scores what customers are told (ADR 0018) on simulated ground truth. The trips are the 4 weeks after the window
 * evaluation's calibration week, with a fifth of them held up once on the way to a stop, tracked fix by fix as
 * tracking-streams tracks them, with the windows calibrated on that week. Their progress and stop events go through
 * each policy's rules in the order they were made, and what the customer of each stop was told is checked against
 * when the truck really got there. Writes {@code target/notification-evaluation.md}; ADR 0018 quotes it.
 */
class NotificationEvaluationTest {

    static final double HOLD_UP_SHARE = 0.2;
    static final Duration HOLD_UP_MIN = Duration.ofMinutes(5);
    static final Duration HOLD_UP_MAX = Duration.ofMinutes(20);
    /** A hold-up is put on a leg at least this long, from 30% to 70% of the way: well away from either stop. */
    static final double HOLD_UP_LEG_MIN_M = 400;
    static final String DEFAULTS = "**Tolerance 5 min, at most every 5 min (the defaults)**";
    /** Weeks of trips after the calibration week, so that the hold-ups number in the hundreds. */
    static final int WEEKS = 4;
    /** ADR 0009's arrival evaluation counts an arrival as correct up to this long before the truck parked. */
    static final Duration EARLY = Scorecard.EARLY;

    /** A way of telling customers: the notifier with these settings, or, without settings, every new window. */
    record Policy(String name, Notifier.Settings settings) {

        Duration tolerance() {
            return settings == null ? Duration.ZERO : settings.tolerance();
        }
    }

    /** What the customer of one stop was told under one policy, and when the truck really got there. */
    record StopOutcome(boolean swapped, boolean afterHoldUp, SimulatedRun.Visit visit, List<Notification> windows,
                       Notification arrived) {

        /** The windows told before the truck got there. */
        List<Notification> before() {
            return windows.stream().filter(w -> !w.getDeviceTime().isAfter(visit.arrived())).toList();
        }

        /** Every message for the stop. */
        List<Notification> messages() {
            List<Notification> all = new ArrayList<>(windows);
            if (arrived != null) {
                all.add(arrived);
            }
            return all;
        }
    }

    @Test
    void customersAreToldAgainOnlyWhenTheWindowTheyHaveNoLongerHoldsTheArrival() throws IOException {
        Conditions conditions = Conditions.realistic().withResends(0);
        Traffic traffic = Traffic.city(SimulatedRun.DEPOT, COLOMBO);
        WindowEvaluationTest.Calibration calibration = WindowEvaluationTest.calibrated(conditions, traffic);
        List<SimulatedRun> trips = IntStream.rangeClosed(1, WEEKS)
                .mapToObj(week -> WindowEvaluationTest.weekTrips(week, conditions, traffic,
                        NotificationEvaluationTest::holdUp))
                .flatMap(List::stream)
                .toList();

        List<Policy> policies = List.of(
                new Policy("Every new window, as soon as it changes", null),
                new Policy("The first window only", settings(24 * 60, 0)),
                new Policy("Tolerance 0, no limit", settings(0, 0)),
                new Policy("Tolerance 0, at most every 5 min", settings(0, 5)),
                new Policy("Tolerance 2 min, at most every 5 min", settings(2, 5)),
                new Policy("Tolerance 5 min, no limit", settings(5, 0)),
                new Policy(DEFAULTS, Notifier.Settings.defaults()),
                new Policy("Tolerance 5 min, at most every 10 min", settings(5, 10)),
                new Policy("Tolerance 5 min, at most every 15 min", settings(5, 15)),
                new Policy("Tolerance 10 min, at most every 5 min", settings(10, 5)));

        List<List<List<StopOutcome>>> byTrip = trips.parallelStream()
                .map(run -> outcomes(run, updates(run, calibration.model()), policies))
                .toList();
        List<List<StopOutcome>> byPolicy = new ArrayList<>();
        for (int p = 0; p < policies.size(); p++) {
            int policy = p;
            byPolicy.add(byTrip.stream().flatMap(trip -> trip.get(policy).stream()).toList());
        }

        String report = markdown(trips, policies, byPolicy);
        Path file = Path.of("target", "notification-evaluation.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, report);
        System.out.println(report);

        List<StopOutcome> defaults = byPolicy.get(policies.indexOf(policy(policies, DEFAULTS)));
        List<StopOutcome> told = toldBefore(defaults);
        List<StopOutcome> held = told.stream().filter(StopOutcome::afterHoldUp).toList();
        List<StopOutcome> heldFirstOnly = toldBefore(byPolicy.get(1)).stream().filter(StopOutcome::afterHoldUp)
                .toList();
        assertThat(messagesPerStop(defaults)).as("window messages per stop").isLessThan(2.0);
        assertThat(messagesPerStop(byPolicy.getFirst())).as("every new window")
                .isGreaterThan(10 * messagesPerStop(defaults));
        assertThat(share(told, s -> !inside(s, 5))).as("more than 5 min outside the last window told")
                .isLessThan(0.03);
        assertThat(share(held, s -> !inside(s, 5))).as("the same, after a hold-up").isLessThan(0.06)
                .isLessThan(share(heldFirstOnly, s -> !inside(s, 5)) / 5);
        assertThat(share(defaults, s -> s.arrived() != null && arrivalCorrect(s))).as("told arrived correctly")
                .isGreaterThan(0.97);
        assertThat(defaults.stream().flatMap(s -> s.messages().stream()).map(Notification::getNotificationId))
                .as("ids").doesNotHaveDuplicates();
    }

    /**
     * On about one trip in five, the truck is held up once on its way to a stop, for 5 to 20 minutes: a closed road,
     * an accident. Nothing in the history could have foreseen it. Drawn from a generator of its own, so that the
     * trip is otherwise the same as in the window evaluation.
     */
    static SimulatedRoute holdUp(long seed, SimulatedRoute route) {
        Random random = new Random(Seeds.scramble(seed ^ 0x6A09E667F3BCC909L));
        if (random.nextDouble() >= HOLD_UP_SHARE) {
            return route;
        }
        List<Integer> legs = IntStream.range(0, route.legs().size())
                .filter(i -> route.legs().get(i).stop() >= 0 && route.legs().get(i).lengthM() >= HOLD_UP_LEG_MIN_M)
                .boxed().toList();
        if (legs.isEmpty()) {
            return route;
        }
        int index = legs.get(random.nextInt(legs.size()));
        SimulatedRoute.Leg leg = route.legs().get(index);
        List<SimulatedRoute.Hold> holds = new ArrayList<>(leg.holds());
        long spread = HOLD_UP_MAX.minus(HOLD_UP_MIN).toSeconds();
        holds.add(new SimulatedRoute.Hold(leg.lengthM() * (0.3 + 0.4 * random.nextDouble()),
                HOLD_UP_MIN.plusSeconds(random.nextLong(spread + 1))));
        holds.sort(Comparator.comparingDouble(SimulatedRoute.Hold::atM));
        List<SimulatedRoute.Leg> changed = new ArrayList<>(route.legs());
        changed.set(index, new SimulatedRoute.Leg(leg.from(), leg.to(), holds, leg.stop(), leg.dwell()));
        return new SimulatedRoute(route.depot(), route.plannedStops(), route.plannedDwell(), changed);
    }

    /** The leg with a hold-up, which is also the visit it leads to; -1 for a trip without one. */
    static int heldLeg(SimulatedRoute route) {
        for (int i = 0; i < route.legs().size(); i++) {
            if (route.legs().get(i).holds().stream().anyMatch(h -> h.duration().compareTo(HOLD_UP_MIN) >= 0)) {
                return i;
            }
        }
        return -1;
    }

    private static Notifier.Settings settings(int toleranceMinutes, int intervalMinutes) {
        return new Notifier.Settings(Duration.ofMinutes(toleranceMinutes), Duration.ofMinutes(intervalMinutes),
                Duration.ofMinutes(1));
    }

    /**
     * A trip's progress and stop events, in the order tracking-streams makes them: for each fix in the order it
     * reached the platform, the progress it moves on, if it is the newest, and the stop changes it confirms.
     */
    static List<Object> updates(SimulatedRun run, TravelTimeModel model) {
        RouteGeometry path = RouteGeometry.of(run.plan());
        ArrivalTracker arrivals = new ArrivalTracker(ArrivalTracker.Settings.defaults());
        RouteArrivals arrivalState = null;
        RoutePosition position = null;
        RouteProgress progress = null;
        List<Object> updates = new ArrayList<>();
        for (SimulatedRun.Upload upload : run.uploads()) {
            for (Fix fix : upload.fixes()) {
                position = PositionTracker.apply(position, EtaEvaluationTest.ping(run, fix, upload.at()));
                RouteProgress next = ProgressTracker.update(progress, position, path, model);
                if (next != null) {
                    progress = next;
                    updates.add(next);
                }
                ArrivalTracker.Result result = arrivals.accept(arrivalState, fix, run.plan());
                arrivalState = result.state();
                updates.addAll(result.events());
            }
        }
        return updates;
    }

    /** For each policy, what the customer of each of the trip's stops was told. */
    private static List<List<StopOutcome>> outcomes(SimulatedRun run, List<Object> updates, List<Policy> policies) {
        boolean swapped = EtaEvaluationTest.swapped(run);
        int heldLeg = heldLeg(run.route());
        List<List<StopOutcome>> outcomes = new ArrayList<>();
        for (Policy policy : policies) {
            List<Notification> messages = policy.settings() == null
                    ? everyNewWindow(updates)
                    : notify(new Notifier(policy.settings()), updates);
            Map<String, List<Notification>> byStop = messages.stream()
                    .collect(Collectors.groupingBy(Notification::getStopId));
            List<StopOutcome> stops = new ArrayList<>();
            for (int v = 0; v < run.visits().size(); v++) {
                SimulatedRun.Visit visit = run.visits().get(v);
                List<Notification> told = byStop.getOrDefault(visit.stopId(), List.of());
                stops.add(new StopOutcome(swapped, heldLeg >= 0 && v >= heldLeg, visit,
                        told.stream().filter(n -> n.getKind() != NotificationKind.ARRIVED).toList(),
                        told.stream().filter(n -> n.getKind() == NotificationKind.ARRIVED).findFirst().orElse(null)));
            }
            outcomes.add(stops);
        }
        return outcomes;
    }

    /** The updates through the notifier's rules, as the notifier runs them. */
    static List<Notification> notify(Notifier notifier, List<Object> updates) {
        RouteNotifications state = null;
        List<Notification> messages = new ArrayList<>();
        for (Object update : updates) {
            Notifier.Result result = update instanceof RouteProgress progress
                    ? notifier.onProgress(state, progress)
                    : notifier.onStopEvent(state, (StopEvent) update);
            state = result.state();
            messages.addAll(result.notifications());
        }
        return messages;
    }

    /** Every new window, rounded out to whole minutes, told as soon as it differs from the one told before. */
    private static List<Notification> everyNewWindow(List<Object> updates) {
        Map<String, Notification> told = new HashMap<>();
        List<Notification> messages = new ArrayList<>();
        for (Object update : updates) {
            if (!(update instanceof RouteProgress progress) || progress.getStatus() != RouteStatus.IN_PROGRESS
                    || progress.getDrivenSeconds() <= 0) {
                continue;
            }
            for (StopProgress stop : progress.getStops()) {
                if (stop.getPassed() || stop.getWindowStart() == null) {
                    continue;
                }
                Instant start = Instant.ofEpochSecond(Math.floorDiv(stop.getWindowStart().getEpochSecond(), 60) * 60);
                Instant end = Instant.ofEpochSecond(
                        Math.ceilDiv(stop.getWindowEnd().toEpochMilli(), 60_000) * 60);
                Notification last = told.get(stop.getStopId());
                if (last != null && last.getWindowStart().equals(start) && last.getWindowEnd().equals(end)) {
                    continue;
                }
                Notification message = Notification.newBuilder()
                        .setNotificationId(stop.getStopId() + "/" + progress.getDeviceTime())
                        .setRouteId(progress.getRouteId())
                        .setPlanVersion(progress.getPlanVersion())
                        .setStopId(stop.getStopId())
                        .setSequence(last == null ? 1 : last.getSequence() + 1)
                        .setKind(last == null ? NotificationKind.WINDOW : NotificationKind.WINDOW_CHANGED)
                        .setDeviceTime(progress.getDeviceTime())
                        .setWindowStart(start)
                        .setWindowEnd(end)
                        .build();
                told.put(stop.getStopId(), message);
                messages.add(message);
            }
        }
        return messages;
    }

    private static double share(List<StopOutcome> stops, Predicate<StopOutcome> test) {
        return stops.stream().filter(test).count() / (double) stops.size();
    }

    private static boolean inside(Instant arrival, Notification window, Duration tolerance) {
        return !arrival.isBefore(window.getWindowStart().minus(tolerance))
                && !arrival.isAfter(window.getWindowEnd().plus(tolerance));
    }

    private static double minutes(Instant from, Instant to) {
        return Duration.between(from, to).toMillis() / 60_000.0;
    }

    private static double median(double[] values) {
        if (values.length == 0) {
            return Double.NaN;
        }
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private static String markdown(List<SimulatedRun> trips, List<Policy> policies,
                                   List<List<StopOutcome>> byPolicy) {
        List<StopOutcome> defaults = byPolicy.get(policies.indexOf(policy(policies, DEFAULTS)));
        StringBuilder md = new StringBuilder("# What customers are told, on simulated ground truth\n\n");
        md.append(String.format(Locale.ROOT, "%,d trips over the %d weeks after the window evaluation's calibration "
                        + "week, %,d stops. On %d trips the truck was held up once on its way to a stop, for %d to %d "
                        + "minutes, which nothing in the history foresaw: %d stops came after a hold-up. On %d trips "
                        + "the driver visited two stops in the other order. Every trip is tracked fix by fix as "
                        + "tracking-streams tracks it, with the windows calibrated on the calibration week, and its "
                        + "progress and stop events go through each policy's rules in the order they were made.%n%n"
                        + "For each stop, the last window told before the truck got there is checked against when it "
                        + "really got there: inside the window, or more than 5 minutes outside it. %d stops were never "
                        + "told a window before the truck got there, and are left out of those shares.%n%n",
                trips.size(), WEEKS, defaults.size(), trips.stream().filter(run -> heldLeg(run.route()) >= 0).count(),
                HOLD_UP_MIN.toMinutes(), HOLD_UP_MAX.toMinutes(),
                defaults.stream().filter(StopOutcome::afterHoldUp).count(),
                trips.stream().filter(EtaEvaluationTest::swapped).count(),
                defaults.size() - toldBefore(defaults).size()));
        md.append("| Policy | Window messages per stop | Stops told 3 or more | Inside the last window told "
                + "| More than 5 min outside it | After a hold-up: inside, more than 5 min out, messages per stop "
                + "| Two stops swapped: inside, more than 5 min out | Last window's width, min "
                + "| Windows told after the truck got there |\n|---|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (int p = 0; p < policies.size(); p++) {
            List<StopOutcome> stops = byPolicy.get(p);
            List<StopOutcome> told = toldBefore(stops);
            List<StopOutcome> held = told.stream().filter(StopOutcome::afterHoldUp).toList();
            List<StopOutcome> swapped = told.stream().filter(StopOutcome::swapped).toList();
            md.append(String.format(Locale.ROOT,
                    "| %s | %.2f | %.1f%% | %.1f%% | %.1f%% | %.1f%%, %.1f%%, %.2f | %.1f%%, %.1f%% | %.1f | %d |%n",
                    policies.get(p).name(), messagesPerStop(stops),
                    share(stops, s -> s.windows().size() >= 3) * 100,
                    share(told, s -> inside(s, 0)) * 100, share(told, s -> !inside(s, 5)) * 100,
                    share(held, s -> inside(s, 0)) * 100, share(held, s -> !inside(s, 5)) * 100,
                    messagesPerStop(held),
                    share(swapped, s -> inside(s, 0)) * 100, share(swapped, s -> !inside(s, 5)) * 100,
                    told.stream().mapToDouble(s -> minutes(s.before().getLast().getWindowStart(),
                            s.before().getLast().getWindowEnd())).average().orElse(Double.NaN),
                    stops.stream().mapToLong(s -> s.windows().size() - s.before().size()).sum()));
        }

        List<StopOutcome> told = toldBefore(defaults);
        List<StopOutcome> late = defaults.stream().filter(s -> s.windows().size() > s.before().size()).toList();
        md.append(String.format(Locale.ROOT, "%nThe first window, told once the truck is on its way, is the same "
                        + "under every policy: it held %.1f%% of arrivals, and %.1f%% after a hold-up. With the "
                        + "defaults, the windows told after the truck got there went to %d stops: %d before their "
                        + "arrival was confirmed, and %d to stops whose arrival never was.%n",
                share(told, s -> inside(s.visit().arrived(), s.before().getFirst(), Duration.ZERO)) * 100,
                share(told.stream().filter(StopOutcome::afterHoldUp).toList(),
                        s -> inside(s.visit().arrived(), s.before().getFirst(), Duration.ZERO)) * 100,
                late.size(), late.stream().filter(s -> s.arrived() != null).count(),
                late.stream().filter(s -> s.arrived() == null).count()));

        List<StopOutcome> arrived = defaults.stream().filter(s -> s.arrived() != null).toList();
        List<StopOutcome> correct = arrived.stream().filter(NotificationEvaluationTest::arrivalCorrect).toList();
        List<StopOutcome> early = arrived.stream().filter(s -> s.arrived().getDeviceTime()
                .isBefore(s.visit().arrived().minus(EARLY))).toList();
        List<StopOutcome> never = defaults.stream().filter(s -> s.arrived() == null).toList();
        double[] delays = correct.stream().mapToDouble(s -> seconds(s.visit().arrived(), s.arrived().getDeviceTime()))
                .toArray();
        md.append(String.format(Locale.ROOT, "%nArrived messages, the same under every policy but the first, "
                        + "which tells windows only: %,d of %,d stops were told, %,d of them correctly by ADR 0009's "
                        + "test (no more than %d s before the truck parked, and before it left), a median %.0f s after the truck parked (p90 %.0f s). "
                        + "%d were told more than %d s before the truck parked, %d of them at stops after a hold-up, "
                        + "and %d after it had left. %d stops were never told, %d of them on trips with two stops "
                        + "swapped.%n",
                arrived.size(), defaults.size(), correct.size(), EARLY.toSeconds(), median(delays),
                percentile(delays, 90), early.size(), EARLY.toSeconds(),
                early.stream().filter(StopOutcome::afterHoldUp).count(),
                arrived.size() - correct.size() - early.size(), never.size(),
                never.stream().filter(StopOutcome::swapped).count()));
        return md.toString();
    }

    private static Policy policy(List<Policy> policies, String name) {
        return policies.stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow();
    }

    /** The stops told a window before the truck got there. */
    private static List<StopOutcome> toldBefore(List<StopOutcome> stops) {
        return stops.stream().filter(s -> !s.before().isEmpty()).toList();
    }

    private static double messagesPerStop(List<StopOutcome> stops) {
        return stops.stream().mapToInt(s -> s.windows().size()).average().orElse(Double.NaN);
    }

    /** ADR 0009's test of an arrival alert: no more than a minute before the truck parked, and before it left. */
    static boolean arrivalCorrect(StopOutcome stop) {
        Instant at = stop.arrived().getDeviceTime();
        return !at.isBefore(stop.visit().arrived().minus(EARLY)) && !at.isAfter(stop.visit().departed());
    }

    private static double seconds(Instant from, Instant to) {
        return Duration.between(from, to).toMillis() / 1000.0;
    }

    private static double percentile(double[] values, int percentile) {
        if (values.length == 0) {
            return Double.NaN;
        }
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[Math.min(sorted.length - 1, (int) Math.ceil(percentile / 100.0 * sorted.length) - 1)];
    }

    /** Whether the truck got there within {@code minutes} of the last window told before it did. */
    private static boolean inside(StopOutcome stop, int minutes) {
        return inside(stop.visit().arrived(), stop.before().getLast(), Duration.ofMinutes(minutes));
    }
}
