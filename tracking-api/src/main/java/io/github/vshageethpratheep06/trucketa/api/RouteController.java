package io.github.vshageethpratheep06.trucketa.api;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.vshageethpratheep06.trucketa.api.live.LiveUpdates;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.CustomerNotification;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.Route;
import io.github.vshageethpratheep06.trucketa.api.views.RouteViews.StopStatus;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/v1")
class RouteController {

    private final RouteStore store;
    private final LiveUpdates live;
    private final JsonMapper json;

    RouteController(RouteStore store, LiveUpdates live, JsonMapper json) {
        this.store = store;
        this.live = live;
        this.json = json;
    }

    /** Every active route with its plan, latest progress and stop statuses: what the map draws on load. */
    @GetMapping("/routes")
    List<Route> routes() {
        return store.activeRoutes();
    }

    @GetMapping("/routes/{routeId}")
    ResponseEntity<Route> route(@PathVariable String routeId) {
        return ResponseEntity.of(store.route(routeId));
    }

    /**
     * What the customer of each of the route's stops has been told, oldest first (ADR 0018); empty for a route
     * without messages.
     */
    @GetMapping("/routes/{routeId}/notifications")
    List<CustomerNotification> notifications(@PathVariable String routeId) {
        return store.notifications(routeId);
    }

    /**
     * One route as it changes: its current progress, stop statuses and messages to customers first, then every
     * newer one, as {@code progress}, {@code stop} and {@code notification} events.
     */
    @GetMapping(path = "/routes/{routeId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter streamRoute(@PathVariable String routeId) throws IOException {
        SseEmitter emitter = live.subscribe(routeId);
        Optional<Route> current = store.route(routeId);
        if (current.isPresent()) {
            if (current.get().progress() != null) {
                send(emitter, RouteStore.PROGRESS_EVENT, current.get().progress());
            }
            for (StopStatus stop : current.get().stops()) {
                send(emitter, RouteStore.STOP_EVENT, stop);
            }
            for (CustomerNotification notification : current.get().notifications()) {
                send(emitter, RouteStore.NOTIFICATION_EVENT, notification);
            }
        }
        return emitter;
    }

    private void send(SseEmitter emitter, String event, Object body) throws IOException {
        emitter.send(SseEmitter.event().name(event).data(json.writeValueAsString(body), MediaType.APPLICATION_JSON));
    }

    /** Every change of every route, for the dispatcher map. */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter streamAll() {
        return live.subscribe(null);
    }
}
