package io.github.vshageethpratheep06.trucketa.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import io.github.vshageethpratheep06.trucketa.simulator.domain.GeoPoint;
import io.github.vshageethpratheep06.trucketa.simulator.domain.Traffic;

class SimulatorPropertiesTest {

    private static final GeoPoint DEPOT = new GeoPoint(6.9271, 79.8612);
    private static final Instant MONDAY_8AM_COLOMBO = Instant.parse("2026-12-14T02:30:00Z");

    @Test
    void trucksDriveInTheCitysTrafficAroundTheDepotInColomboTime() {
        Traffic traffic = bind(Map.of()).cityTraffic();

        assertThat(traffic.speedFactor(DEPOT, MONDAY_8AM_COLOMBO)).as("a rush hour").isCloseTo(0.4, within(1e-9));
        assertThat(traffic.speedFactor(DEPOT, MONDAY_8AM_COLOMBO.plusSeconds(4 * 3600))).isCloseTo(0.7, within(1e-9));
    }

    @Test
    void trafficCanBeTurnedOff() {
        Traffic traffic = bind(Map.of("trucketa.simulator.traffic", "false")).cityTraffic();

        assertThat(traffic.speedFactor(DEPOT, MONDAY_8AM_COLOMBO)).isEqualTo(1);
    }

    private static SimulatorProperties bind(Map<String, String> configuration) {
        return new Binder(new MapConfigurationPropertySource(configuration))
                .bindOrCreate("trucketa.simulator", SimulatorProperties.class);
    }
}
