package io.github.vshageethpratheep06.trucketa.loadtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.vshageethpratheep06.trucketa.simulator.domain.GeoPoint;
import io.github.vshageethpratheep06.trucketa.simulator.domain.SimulatedDevice.Fix;

class JsonTest {

    private static final Fix FIX = new Fix("p-1", "R-1", "L-00001", Instant.parse("2026-12-14T03:00:01.250Z"),
            6.9271, 79.8612, 11.5, 90.0, 9.25);

    @Test
    void writesABatchOfFixesAsTheIngestApiTakesIt() {
        assertThat(Json.pings(List.of(FIX, FIX))).isEqualTo("""
                {"pings":[{"pingId":"p-1","routeId":"R-1","truckId":"L-00001","deviceTime":"2026-12-14T03:00:01.250Z",\
                "lat":6.9271,"lon":79.8612,"speedMps":11.5,"headingDeg":90.0,"accuracyM":9.25},\
                {"pingId":"p-1","routeId":"R-1","truckId":"L-00001","deviceTime":"2026-12-14T03:00:01.250Z",\
                "lat":6.9271,"lon":79.8612,"speedMps":11.5,"headingDeg":90.0,"accuracyM":9.25}]}""");
    }

    @Test
    void writesARoutePlanWithAnIdSequenceAndDwellForEachStop() {
        String json = Json.plan("R-1", "L-00001", LocalDate.of(2026, 12, 14), new GeoPoint(6.9, 79.8),
                List.of(new GeoPoint(6.95, 79.85), new GeoPoint(6.97, 79.87)), Duration.ofMinutes(2), 11.0);

        assertThat(json).isEqualTo("""
                {"routeId":"R-1","truckId":"L-00001","version":1,"serviceDate":"2026-12-14",\
                "depot":{"lat":6.9,"lon":79.8},"stops":[\
                {"stopId":"R-1-S01","sequence":1,"lat":6.95,"lon":79.85,"plannedDwellSeconds":120},\
                {"stopId":"R-1-S02","sequence":2,"lat":6.97,"lon":79.87,"plannedDwellSeconds":120}],\
                "returnsToDepot":true,"plannedSpeedMps":11.0}""");
    }

    @Test
    void escapesQuotesBackslashesAndControlCharacters() {
        Fix odd = new Fix("a\"b\\c\nd", "R-1", "L-00001", FIX.deviceTime(), 1, 2, 3, 4, 5);

        assertThat(Json.pings(List.of(odd))).startsWith("""
                {"pings":[{"pingId":"a\\"b\\\\c\\u000ad",""");
    }

    @Test
    void refusesNumbersThatJsonCannotHold() {
        Fix lost = new Fix("p-1", "R-1", "L-00001", FIX.deviceTime(), Double.NaN, 2, 3, 4, 5);

        assertThatThrownBy(() -> Json.pings(List.of(lost))).isInstanceOf(IllegalArgumentException.class);
    }
}
