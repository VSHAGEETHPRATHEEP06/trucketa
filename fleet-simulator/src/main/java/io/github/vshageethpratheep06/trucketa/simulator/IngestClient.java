package io.github.vshageethpratheep06.trucketa.simulator;

import java.time.LocalDate;
import java.util.List;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice.Fix;

@Component
class IngestClient {

    /** Matches the ingest API's request bodies. */
    record Batch(List<Fix> pings) {
    }

    record Plan(String routeId, String truckId, int version, LocalDate serviceDate, Point depot,
                List<Stop> stops, boolean returnsToDepot, double plannedSpeedMps) {
    }

    record Point(double lat, double lon) {
    }

    record Stop(String stopId, int sequence, double lat, double lon, int plannedDwellSeconds) {
    }

    static final int MAX_BATCH = 500;

    private final RestClient http;

    IngestClient(RestClient.Builder builder, SimulatorProperties properties) {
        this.http = builder.baseUrl(properties.ingestUrl().toString()).build();
    }

    void send(List<Fix> fixes) {
        for (int from = 0; from < fixes.size(); from += MAX_BATCH) {
            List<Fix> chunk = fixes.subList(from, Math.min(from + MAX_BATCH, fixes.size()));
            http.post().uri("/v1/pings")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Batch(chunk))
                    .retrieve()
                    .toBodilessEntity();
        }
    }

    void submit(Plan plan) {
        http.post().uri("/v1/route-plans")
                .contentType(MediaType.APPLICATION_JSON)
                .body(plan)
                .retrieve()
                .toBodilessEntity();
    }
}
