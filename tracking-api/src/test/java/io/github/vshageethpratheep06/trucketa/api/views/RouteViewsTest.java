package io.github.vshageethpratheep06.trucketa.api.views;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.api.Routes;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.CustomerNotification;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Plan;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.PlannedStop;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Progress;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.StopStatus;
import io.github.vshageethpratheep06.trucketa.contracts.Notification;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.StopEvent;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;
import tools.jackson.databind.json.JsonMapper;

class RouteViewsTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aPlanListsItsStopsInSequenceOrder() {
        Plan plan = RouteViews.of(Routes.plan("R-1"));

        assertThat(plan.stops()).extracting(PlannedStop::sequence).containsExactly(1, 2);
        assertThat(plan.depot()).isEqualTo(new RouteViews.Point(6.9271, 79.8612));
        assertThat(plan.returnsToDepot()).isTrue();
    }

    @Test
    void progressKeepsAStopWithoutAnEta() {
        Progress progress = RouteViews.of(Routes.progress("R-1", 60));

        assertThat(progress.status()).isEqualTo("IN_PROGRESS");
        assertThat(progress.stops().get(0).eta()).isEqualTo(Routes.T0.plusSeconds(150));
        assertThat(progress.stops().get(1).eta()).isNull();
    }

    @Test
    void progressCarriesTheHistoryEtaItsWindowAndTheModelBuildBehindIt() {
        Progress progress = RouteViews.of(Routes.progress("R-1", 60));

        assertThat(progress.stops().get(0).historyEta()).isEqualTo(Routes.T0.plusSeconds(180));
        assertThat(progress.stops().get(0).windowStart()).isEqualTo(Routes.T0.plusSeconds(120));
        assertThat(progress.stops().get(0).windowEnd()).isEqualTo(Routes.T0.plusSeconds(300));
        assertThat(progress.stops().get(1).historyEta()).isNull();
        assertThat(progress.stops().get(1).windowStart()).isNull();
        assertThat(progress.travelTimesVersion()).isEqualTo("2026-12-10T22:30:00Z");
    }

    @Test
    void aStopKeepsItsArrivalWhenTheTruckLeaves() {
        StopEvent arrival = Routes.stopEvent("R-1", 1, StopState.AT_STOP, 220);
        arrival.setOutOfSequence(true);

        StopStatus approaching = StopStatus.after(null, Routes.stopChange("R-1", 1, StopState.APPROACHING, 100));
        StopStatus arrived = StopStatus.after(approaching, RouteViews.of(arrival));
        StopStatus departed = StopStatus.after(arrived, Routes.stopChange("R-1", 1, StopState.DEPARTED, 300));

        assertThat(approaching.state()).isEqualTo("APPROACHING");
        assertThat(approaching.arrivedAt()).isNull();
        assertThat(arrived.arrivedAt()).isEqualTo(Routes.T0.plusSeconds(160));
        assertThat(departed.state()).isEqualTo("DEPARTED");
        assertThat(departed.arrivedAt()).isEqualTo(Routes.T0.plusSeconds(160));
        assertThat(departed.departedAt()).isEqualTo(Routes.T0.plusSeconds(295));
        assertThat(departed.outOfSequence()).isTrue();
        assertThat(departed.updatedAt()).isEqualTo(Routes.T0.plusSeconds(300));
        assertThat(departed.eventId()).endsWith("/DEPARTED/" + Routes.T0.plusSeconds(295).toEpochMilli());
    }

    @Test
    void aChangedWindowKeepsTheWindowToldBefore() {
        Notification changed = Routes.notification("R-1", 1, NotificationKind.WINDOW_CHANGED, 2, 300);
        changed.setPreviousStart(Routes.T0.plusSeconds(600));
        changed.setPreviousEnd(Routes.T0.plusSeconds(1200));

        CustomerNotification view = RouteViews.of(changed);

        assertThat(view.kind()).isEqualTo("WINDOW_CHANGED");
        assertThat(view.sequence()).isEqualTo(2);
        assertThat(view.deviceTime()).isEqualTo(Routes.T0.plusSeconds(300));
        assertThat(view.windowStart()).isEqualTo(Routes.T0.plusSeconds(900));
        assertThat(view.windowEnd()).isEqualTo(Routes.T0.plusSeconds(1500));
        assertThat(view.previousStart()).isEqualTo(Routes.T0.plusSeconds(600));
        assertThat(view.previousEnd()).isEqualTo(Routes.T0.plusSeconds(1200));
        assertThat(view.arrivedAt()).isNull();
        assertThat(json.readValue(json.writeValueAsString(view), CustomerNotification.class)).isEqualTo(view);
    }

    @Test
    void timesAreIsoStringsInJsonAndSurviveARoundTrip() {
        Progress progress = Routes.progressView("R-1", 60);

        String body = json.writeValueAsString(progress);

        assertThat(body).contains("\"deviceTime\":\"2026-12-11T08:01:00Z\"");
        assertThat(json.readValue(body, Progress.class)).isEqualTo(progress);
        Plan plan = Routes.planView("R-1");
        assertThat(json.readValue(json.writeValueAsString(plan), Plan.class)).isEqualTo(plan);
        StopStatus stop = StopStatus.after(null, Routes.stopChange("R-1", 1, StopState.APPROACHING, 100));
        assertThat(json.readValue(json.writeValueAsString(stop), StopStatus.class)).isEqualTo(stop);
    }
}
