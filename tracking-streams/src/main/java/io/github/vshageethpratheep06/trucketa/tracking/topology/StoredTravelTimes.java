package io.github.vshageethpratheep06.trucketa.tracking.topology;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.vshageethpratheep06.trucketa.contracts.HourPace;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.contracts.StopDwell;
import io.github.vshageethpratheep06.trucketa.contracts.WindowCalibration;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.HourBucket;
import io.github.vshageethpratheep06.trucketa.travel.Pace;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimes;

/**
 * The segment travel times in the global store, as an ETA reads them (ADR 0015).
 *
 * <p>The nightly job publishes a build in one transaction with the city record last, on a topic of one partition,
 * and the global store applies records in order. So once the city record of a build is in the store, all its tiles
 * are too. The city record says which build is current; a tile record of any other build is ignored, and that tile
 * gets the city's pace. Paces are cached until the build changes. The city record also says how much longer than
 * planned stops have taken (ADR 0016); without that, planned dwells are taken as they are. It also carries the
 * calibration of delivery windows (ADR 0017); without it, there are none. A record that cannot be used is ignored
 * too, with a warning, rather than failing the stream thread on every position.
 */
final class StoredTravelTimes {

    static final String CITY = "city";
    private static final Logger log = LoggerFactory.getLogger(StoredTravelTimes.class);
    private static final Pace[] NONE = new Pace[0];

    private final Function<String, SegmentTravelTimes> lookup;
    private final Map<Tile, Pace[]> tiles = new HashMap<>();
    private Build build;
    private String unusable;

    /** @param lookup the stored record of a segment id, or {@code null} */
    StoredTravelTimes(Function<String, SegmentTravelTimes> lookup) {
        this.lookup = lookup;
    }

    /** The current build, or {@code null} if none has been published. */
    TravelTimes current() {
        SegmentTravelTimes city = lookup.apply(CITY);
        if (city == null) {
            return null;
        }
        if (build == null || !build.version.equals(city.getModelVersion())) {
            Pace[] paces = paces(city);
            ZoneId zone = zone(city);
            if (paces == NONE || zone == null) {
                return null;
            }
            tiles.clear();
            build = new Build(city.getModelVersion(), zone, paces, dwellFactor(city), windows(city));
        }
        return build;
    }

    private Pace[] paces(SegmentTravelTimes record) {
        List<HourPace> hours = record.getHours();
        if (hours.size() != HourBucket.COUNT) {
            warn(record, hours.size() + " hours instead of " + HourBucket.COUNT);
            return NONE;
        }
        Pace[] paces = new Pace[HourBucket.COUNT];
        for (int b = 0; b < HourBucket.COUNT; b++) {
            HourPace hour = hours.get(b);
            if (!(hour.getMeanSecondsPerKm() > 0)) {
                warn(record, "a mean pace of " + hour.getMeanSecondsPerKm() + " s/km in hour bucket " + b);
                return NONE;
            }
            paces[b] = new Pace(hour.getMeanSecondsPerKm(), hour.getP10SecondsPerKm(), hour.getP50SecondsPerKm(),
                    hour.getP90SecondsPerKm(), hour.getSamples(), Pace.Source.valueOf(hour.getSource().name()));
        }
        return paces;
    }

    private double dwellFactor(SegmentTravelTimes city) {
        StopDwell dwell = city.getDwell();
        if (dwell == null) {
            return 1; // too few stop visits behind this build, or a build from before dwells were learned
        }
        if (!(dwell.getRatio() > 0) || Double.isInfinite(dwell.getRatio())) {
            warn(city, "a dwell ratio of " + dwell.getRatio());
            return 1;
        }
        return dwell.getRatio();
    }

    private EtaWindows windows(SegmentTravelTimes city) {
        WindowCalibration calibration = city.getWindows();
        if (calibration == null) {
            return null; // too few past ETAs scored yet, or a build from before windows
        }
        try {
            return new EtaWindows(calibration.getCoverage(), calibration.getBins().stream()
                    .map(bin -> new EtaWindows.Bin(bin.getFromMinutes(), bin.getPredictions(), bin.getStartSeconds(),
                            bin.getEndSeconds()))
                    .toList());
        } catch (IllegalArgumentException e) {
            warn(city, "windows " + e.getMessage());
            return null;
        }
    }

    private ZoneId zone(SegmentTravelTimes record) {
        try {
            return ZoneId.of(record.getZone());
        } catch (DateTimeException e) {
            warn(record, "the time zone " + record.getZone());
            return null;
        }
    }

    private void warn(SegmentTravelTimes record, String problem) {
        String key = record.getSegmentId() + "@" + record.getModelVersion();
        if (!key.equals(unusable)) { // once per record, not once per position
            unusable = key;
            log.warn("Ignoring travel times for {} of build {}: {}", record.getSegmentId(), record.getModelVersion(),
                    problem);
        }
    }

    private final class Build implements TravelTimes {

        private final String version;
        private final ZoneId zone;
        private final Pace[] city;
        private final double dwellFactor;
        private final EtaWindows windows;

        Build(String version, ZoneId zone, Pace[] city, double dwellFactor, EtaWindows windows) {
            this.version = version;
            this.zone = zone;
            this.city = city;
            this.dwellFactor = dwellFactor;
            this.windows = windows;
        }

        @Override
        public Pace pace(Tile tile, int bucket) {
            Pace[] paces = tiles.computeIfAbsent(tile, this::load);
            return (paces == NONE ? city : paces)[bucket];
        }

        private Pace[] load(Tile tile) {
            SegmentTravelTimes record = lookup.apply(tile.id());
            return record != null && record.getModelVersion().equals(version) ? paces(record) : NONE;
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

        @Override
        public EtaWindows windows() {
            return windows;
        }
    }
}
