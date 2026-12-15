package io.github.vshageethpratheep06.trucketa.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.vshageethpratheep06.trucketa.api.live.LiveUpdates;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Route;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.StopStatus;
import io.github.vshageethpratheep06.trucketa.contracts.NotificationKind;
import io.github.vshageethpratheep06.trucketa.contracts.StopState;

@WebMvcTest(RouteController.class)
class RouteControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    RouteStore store;

    @MockitoBean
    LiveUpdates live;

    @Test
    void theMapsFilesAreFetchedAgainOnEveryLoad() throws Exception {
        for (String file : List.of("/index.html", "/map.js", "/map.css")) {
            mvc.perform(get(file))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
                    .andExpect(header().doesNotExist(HttpHeaders.LAST_MODIFIED));
        }
    }

    @Test
    void listsActiveRoutesWithPlanProgressAndStops() throws Exception {
        StopStatus arrived = StopStatus.after(null, Routes.stopChange("R-1", 1, StopState.AT_STOP, 220));
        when(store.activeRoutes()).thenReturn(List.of(
                new Route(Routes.planView("R-1"), Routes.progressView("R-1", 60), List.of(arrived),
                        List.of(Routes.notificationView("R-1", 1, NotificationKind.WINDOW, 1, 30)))));

        mvc.perform(get("/v1/routes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].plan.routeId").value("R-1"))
                .andExpect(jsonPath("$[0].plan.stops[0].sequence").value(1))
                .andExpect(jsonPath("$[0].progress.deviceTime").value("2026-12-11T08:01:00Z"))
                .andExpect(jsonPath("$[0].progress.stops[0].eta").value("2026-12-11T08:02:30Z"))
                .andExpect(jsonPath("$[0].stops[0].stopId").value("R-1-S01"))
                .andExpect(jsonPath("$[0].stops[0].state").value("AT_STOP"))
                .andExpect(jsonPath("$[0].stops[0].arrivedAt").value("2026-12-11T08:02:40Z"))
                .andExpect(jsonPath("$[0].notifications[0].kind").value("WINDOW"))
                .andExpect(jsonPath("$[0].notifications[0].windowStart").value("2026-12-11T08:10:30Z"));
    }

    @Test
    void listsWhatTheCustomersOfARoutesStopsWereTold() throws Exception {
        when(store.notifications("R-1")).thenReturn(List.of(
                Routes.notificationView("R-1", 1, NotificationKind.WINDOW, 1, 30),
                Routes.notificationView("R-1", 1, NotificationKind.ARRIVED, 2, 200)));

        mvc.perform(get("/v1/routes/R-1/notifications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].notificationId").value("R-1/R-1-S01/WINDOW/2026-12-11T08:00:30Z"))
                .andExpect(jsonPath("$[0].windowEnd").value("2026-12-11T08:20:30Z"))
                .andExpect(jsonPath("$[1].kind").value("ARRIVED"))
                .andExpect(jsonPath("$[1].arrivedAt").value("2026-12-11T08:02:20Z"))
                .andExpect(jsonPath("$[1].windowStart").doesNotExist());
    }

    @Test
    void anUnknownRouteIsNotFound() throws Exception {
        when(store.route("R-404")).thenReturn(Optional.empty());

        mvc.perform(get("/v1/routes/R-404")).andExpect(status().isNotFound());
    }
}
