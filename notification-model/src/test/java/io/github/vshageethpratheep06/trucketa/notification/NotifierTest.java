package io.github.vshageethpratheep06.trucketa.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.RouteNotifications;
import io.github.vshageethpratheep06.trucketa.contracts.RouteProgress;
import io.github.vshageethpratheep06.trucketa.contracts.RouteStatus;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopProgress;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;

class NotifierTest {

    static final Instant T0 = Instant.parse("2026-12-12T09:00:00Z");

    final Notifier notifier = new Notifier(
            new Notifier.Settings(Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofMinutes(1)));

    @Test
    void eachStopIsToldItsWindowOnceTheTruckIsOnItsWayRoundedOutToWholeMinutes() {
        StopProgress[] stops = {
                passed("S00"),
                stop("S01", at("09:10:20"), at("09:15:40")),
                stop("S02", at("09:25:00"), at("09:38:10")),
                stop("S03", null, null)}; // no window yet: windows not calibrated, or no history ETA

        Notifier.Result atTheDepot = notifier.onProgress(null, progress(T0, 0, stops));
        assertThat(atTheDepot.notifications()).as("still at the depot").isEmpty();
        assertThat(atTheDepot.state()).isNull();

        Notifier.Result onItsWay = notifier.onProgress(null, progress(at("09:00:30"), 12, stops));
        assertThat(onItsWay.notifications())
                .extracting(Notification::getNotificationId, Notification::getStopId, Notification::getSequence,
                        Notification::getKind, Notification::getWindowStart, Notification::getWindowEnd,
                        Notification::getPreviousStart, Notification::getTravelTimesVersion)
                .containsExactly(
                        tuple("R-1/S01/WINDOW/2026-12-12T09:00:30Z", "S01", 1, NotificationKind.WINDOW,
                                at("09:10:00"), at("09:16:00"), null, "build-7"),
                        tuple("R-1/S02/WINDOW/2026-12-12T09:00:30Z", "S02", 1, NotificationKind.WINDOW,
                                at("09:25:00"), at("09:39:00"), null, "build-7"));
        assertThat(onItsWay.notifications()).allSatisfy(n -> {
            assertThat(n.getRouteId()).isEqualTo("R-1");
            assertThat(n.getPlanVersion()).isEqualTo(2);
            assertThat(n.getDeviceTime()).isEqualTo(at("09:00:30"));
        });

        Notifier.Result again = notifier.onProgress(onItsWay.state(), progress(at("09:00:31"), 13, stops));
        assertThat(again.notifications()).as("told once").isEmpty();
        assertThat(again.state()).isSameAs(onItsWay.state());
    }

    @Test
    void aWindowIsToldAgainOnlyWhenTheCurrentOneReachesFurtherOutsideItThanTheTolerance() {
        RouteNotifications told = told(at("09:00:30"), stop("S01", at("09:10:20"), at("09:15:40")),
                stop("S02", at("09:25:00"), at("09:38:10"))); // S01 [09:10, 09:16], S02 [09:25, 09:39]

        Notifier.Result within = notifier.onProgress(told, progress(at("09:12:00"), 600,
                stop("S01", at("09:13:00"), at("09:21:00")),   // 5 min past the end told: within
                stop("S02", at("09:20:00"), at("09:30:00")))); // 5 min before the start told: within
        assertThat(within.notifications()).isEmpty();

        Notifier.Result beyond = notifier.onProgress(told, progress(at("09:12:00"), 600,
                stop("S01", at("09:13:00"), at("09:21:01")),
                stop("S02", at("09:19:59"), at("09:30:00"))));
        assertThat(beyond.notifications())
                .extracting(Notification::getStopId, Notification::getSequence, Notification::getKind,
                        Notification::getWindowStart, Notification::getWindowEnd, Notification::getPreviousStart,
                        Notification::getPreviousEnd)
                .containsExactly(
                        tuple("S01", 2, NotificationKind.WINDOW_CHANGED, at("09:13:00"), at("09:22:00"),
                                at("09:10:00"), at("09:16:00")),
                        tuple("S02", 2, NotificationKind.WINDOW_CHANGED, at("09:19:00"), at("09:30:00"),
                                at("09:25:00"), at("09:39:00")));

        // Past the rate limit, and more than 5 min past the end first told, but within 5 min of the end told now.
        Notifier.Result later = notifier.onProgress(beyond.state(), progress(at("09:22:30"), 1200,
                stop("S01", at("09:23:00"), at("09:26:59"))));
        assertThat(later.notifications()).as("measured against the window told last").isEmpty();
    }

    @Test
    void aChangeWithinTheMinimumIntervalWaitsAndIsToldOnlyIfItStillStandsWhenTheIntervalIsOver() {
        RouteNotifications told = told(at("09:00:30"), stop("S01", at("09:20:00"), at("09:30:00")),
                stop("S02", at("09:40:00"), at("09:50:00")));

        RouteNotifications state = told;
        for (String time : List.of("09:01:00", "09:05:00", "09:10:29")) {
            Notifier.Result waiting = notifier.onProgress(state, progress(at(time), 60,
                    stop("S01", at("09:31:00"), at("09:41:00")), stop("S02", at("09:51:00"), at("10:01:00"))));
            assertThat(waiting.notifications()).as("rate limited at " + time).isEmpty();
            state = waiting.state();
        }

        Notifier.Result due = notifier.onProgress(state, progress(at("09:10:30"), 600,
                stop("S01", at("09:31:00"), at("09:41:00")),    // still 11 min late: told
                stop("S02", at("09:41:00"), at("09:51:00"))));  // back within the tolerance: not told
        assertThat(due.notifications())
                .extracting(Notification::getStopId, Notification::getKind, Notification::getDeviceTime)
                .containsExactly(tuple("S01", NotificationKind.WINDOW_CHANGED, at("09:10:30")));
    }

    @Test
    void theArrivalIsToldOnceWhenItIsConfirmedAndEndsTheStopsWindows() {
        RouteNotifications told = told(at("09:00:30"), stop("S01", at("09:10:20"), at("09:15:40")));

        assertThat(notifier.onStopEvent(told, event("S01", StopState.APPROACHING, at("09:13:50"),
                at("09:13:50"))).notifications()).as("approaching is no arrival").isEmpty();

        Notifier.Result arrived = notifier.onStopEvent(told, event("S01", StopState.AT_STOP, at("09:14:10"),
                at("09:15:10")));
        assertThat(arrived.notifications())
                .extracting(Notification::getNotificationId, Notification::getSequence, Notification::getKind,
                        Notification::getDeviceTime, Notification::getArrivedAt, Notification::getWindowStart)
                .containsExactly(tuple("R-1/S01/ARRIVED/2026-12-12T09:15:10Z", 2, NotificationKind.ARRIVED,
                        at("09:15:10"), at("09:14:10"), null));

        RouteNotifications after = arrived.state();
        assertThat(notifier.onStopEvent(after, event("S01", StopState.AT_STOP, at("09:14:10"), at("09:15:10")))
                .state()).as("the same arrival again").isSameAs(after);
        assertThat(notifier.onStopEvent(after, event("S01", StopState.AT_STOP, at("09:30:00"), at("09:31:00")))
                .notifications()).as("a second arrival at the same stop").isEmpty();
        assertThat(notifier.onProgress(after, progress(at("09:40:00"), 900,
                stop("S01", at("10:00:00"), at("10:10:00")))).notifications())
                .as("no window after the arrival").isEmpty();

        Notifier.Result neverToldAWindow = notifier.onStopEvent(after, event("S02", StopState.AT_STOP,
                at("09:20:00"), at("09:21:00")));
        assertThat(neverToldAWindow.notifications()).extracting(Notification::getStopId, Notification::getSequence)
                .containsExactly(tuple("S02", 1));
    }

    @Test
    void aCompletedRouteAndAStopAlreadyPassedAreNotTold() {
        RouteNotifications told = told(at("09:00:30"), stop("S01", at("09:10:20"), at("09:15:40")));

        RouteProgress completed = progress(at("09:50:00"), 1800, stop("S01", at("10:30:00"), at("10:40:00")));
        completed.setStatus(RouteStatus.COMPLETED);
        assertThat(notifier.onProgress(told, completed).notifications()).isEmpty();

        StopProgress passed = stop("S01", at("10:30:00"), at("10:40:00"));
        passed.setPassed(true);
        assertThat(notifier.onProgress(told, progress(at("09:50:00"), 1800, passed)).notifications()).isEmpty();
    }

    @Test
    void aNewPlanVersionDoesNotTellAStopAgain() {
        RouteNotifications told = told(at("09:00:30"), stop("S01", at("09:10:20"), at("09:15:40")));
        RouteProgress replanned = progress(at("09:02:00"), 30, stop("S01", at("09:10:20"), at("09:15:40")));
        replanned.setPlanVersion(3);
        assertThat(notifier.onProgress(told, replanned).notifications()).isEmpty();
    }

    @Test
    void aMessageLeavesTheStateItWasGivenAsItWas() {
        RouteNotifications told = told(at("09:00:30"), stop("S01", at("09:10:20"), at("09:15:40")));
        String before = told.toString();

        Notifier.Result changed = notifier.onProgress(told, progress(at("09:30:00"), 900,
                stop("S01", at("09:40:00"), at("09:50:00"))));
        notifier.onStopEvent(changed.state(), event("S01", StopState.AT_STOP, at("09:45:00"), at("09:46:00")));

        assertThat(changed.notifications()).hasSize(1);
        assertThat(told).hasToString(before);
        assertThat(changed.state().getUpdatedAt()).isEqualTo(at("09:30:00"));
    }

    @Test
    void theSameUpdatesGiveTheSameMessagesWithTheSameIds() {
        assertThat(replay()).isEqualTo(replay()).hasSize(4);
    }

    @Test
    void aRouteIsQuietOnceItHasHadNoMessageForTheRetentionPeriod() {
        RouteNotifications told = told(at("09:00:30"), stop("S01", at("09:10:20"), at("09:15:40")));
        Duration day = Duration.ofHours(24);
        assertThat(Notifier.quietSince(told, at("09:00:30").plus(day), day)).isFalse();
        assertThat(Notifier.quietSince(told, at("09:00:31").plus(day), day)).isTrue();
    }

    @Test
    void settingsMustMakeSense() {
        Duration minute = Duration.ofMinutes(1);
        assertThatThrownBy(() -> new Notifier.Settings(minute.negated(), minute, minute))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Notifier.Settings(minute, minute.negated(), minute))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Notifier.Settings(minute, minute, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Notifier.Settings.defaults())
                .isEqualTo(new Notifier.Settings(Duration.ofMinutes(5), Duration.ofMinutes(5), minute));
    }

    /** A short trip's updates, as strings: Avro's generated equals cannot compare a null timestamp. */
    private List<String> replay() {
        List<String> messages = new ArrayList<>();
        Notifier.Result r = notifier.onProgress(null, progress(at("09:00:30"), 12,
                stop("S01", at("09:10:20"), at("09:15:40")), stop("S02", at("09:25:00"), at("09:38:10"))));
        messages.addAll(r.notifications().stream().map(Notification::toString).toList());
        r = notifier.onProgress(r.state(), progress(at("09:12:00"), 600,
                stop("S01", at("09:20:00"), at("09:25:00")), stop("S02", at("09:30:00"), at("09:40:00"))));
        messages.addAll(r.notifications().stream().map(Notification::toString).toList());
        r = notifier.onStopEvent(r.state(), event("S01", StopState.AT_STOP, at("09:21:00"), at("09:22:00")));
        messages.addAll(r.notifications().stream().map(Notification::toString).toList());
        return messages;
    }

    /** The state after the first window was told for every stop given, at {@code time}. */
    private RouteNotifications told(Instant time, StopProgress... stops) {
        Notifier.Result result = notifier.onProgress(null, progress(time, 12, stops));
        assertThat(result.notifications()).hasSize(stops.length);
        return result.state();
    }

    static Instant at(String time) {
        return Instant.parse("2026-12-12T" + time + "Z");
    }

    static RouteProgress progress(Instant deviceTime, double drivenSeconds, StopProgress... stops) {
        return RouteProgress.newBuilder()
                .setRouteId("R-1")
                .setTruckId("T-1")
                .setPlanVersion(2)
                .setDeviceTime(deviceTime)
                .setLat(6.9271)
                .setLon(79.8612)
                .setDistanceAlongM(drivenSeconds * 10)
                .setRouteLengthM(20_000)
                .setOffRouteM(3)
                .setOffRoute(false)
                .setSpeedEstimateMps(10)
                .setStatus(RouteStatus.IN_PROGRESS)
                .setStops(new ArrayList<>(List.of(stops)))
                .setEtaModel("history-v2")
                .setDrivenSeconds(drivenSeconds)
                .setTravelTimesVersion("build-7")
                .build();
    }

    static StopProgress stop(String stopId, Instant windowStart, Instant windowEnd) {
        return StopProgress.newBuilder()
                .setStopId(stopId)
                .setSequence(Integer.parseInt(stopId.substring(1)))
                .setPassed(false)
                .setDistanceRemainingM(5_000)
                .setHistoryEta(windowStart == null ? null : windowStart.plusSeconds(120))
                .setWindowStart(windowStart)
                .setWindowEnd(windowEnd)
                .build();
    }

    static StopProgress passed(String stopId) {
        StopProgress stop = stop(stopId, null, null);
        stop.setPassed(true);
        return stop;
    }

    static StopEvent event(String stopId, StopState state, Instant eventTime, Instant confirmedTime) {
        return StopEvent.newBuilder()
                .setEventId("R-1/2/" + stopId + "/" + state + "/" + eventTime)
                .setRouteId("R-1")
                .setTruckId("T-1")
                .setPlanVersion(2)
                .setStopId(stopId)
                .setSequence(Integer.parseInt(stopId.substring(1)))
                .setState(state)
                .setPreviousState(StopState.EN_ROUTE)
                .setEventTime(eventTime)
                .setConfirmedTime(confirmedTime)
                .setDistanceM(12)
                .build();
    }
}
