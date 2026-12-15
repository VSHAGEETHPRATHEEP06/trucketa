package io.github.vshageethpratheep06.trucketa.tracking;

import java.time.ZoneId;
import java.util.function.BiFunction;

import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.Pace;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimes;

/**
 * Travel times for tests: the pace of each tile in each hour bucket comes from a function, in Colombo time, stops
 * take their planned dwell times {@code dwellFactor}, and history ETAs get {@code windows} (null for none).
 */
public record FixedTravelTimes(String version, BiFunction<Tile, Integer, Double> secondsPerKm, double dwellFactor,
                               EtaWindows windows) implements TravelTimes {

    public static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");

    public FixedTravelTimes(String version, BiFunction<Tile, Integer, Double> secondsPerKm) {
        this(version, secondsPerKm, 1, null);
    }

    public FixedTravelTimes withDwellFactor(double factor) {
        return new FixedTravelTimes(version, secondsPerKm, factor, windows);
    }

    public FixedTravelTimes withWindows(EtaWindows calibrated) {
        return new FixedTravelTimes(version, secondsPerKm, dwellFactor, calibrated);
    }

    public static FixedTravelTimes everywhere(double secondsPerKm) {
        return new FixedTravelTimes("test-1", (tile, bucket) -> secondsPerKm);
    }

    @Override
    public Pace pace(Tile tile, int bucket) {
        double pace = secondsPerKm.apply(tile, bucket);
        return new Pace(pace, pace, pace, pace, 100, Pace.Source.TILE);
    }

    @Override
    public ZoneId zone() {
        return COLOMBO;
    }
}
