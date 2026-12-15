package io.github.vshageethpratheep06.trucketa.travel;

import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import io.github.vshageethpratheep06.trucketa.travel.Pace.Source;

/**
 * The pace of every tile with enough history, in every hour bucket, and the whole city's pace for the rest.
 *
 * <p>For a tile and an hour bucket, {@link #build} takes, in order:
 * <ol>
 *   <li>the tile's own pace in that bucket, if at least {@code minSamples} traversals are behind it;</li>
 *   <li>else the tile's pace over all hours, times the city's pace in that bucket over the city's pace over all
 *       hours: the tile's usual pace, made as much slower as the whole city is at that hour;</li>
 *   <li>else, for a tile with fewer than {@code minSamples} traversals in all, the city's pace in that bucket (or
 *       over all hours, if the bucket itself has too few).</li>
 * </ol>
 *
 * <p>Its {@link #dwellFactor()} is the time trucks really spent at stops over their planned dwell, once at least
 * {@code minSamples} visits are behind it (ADR 0016). Its {@link #windows()}, calibrated separately on how far past
 * ETAs missed, come with {@link #withWindows} (ADR 0017).
 */
public final class TravelTimeModel implements TravelTimes {

    public static final int MIN_SAMPLES = 20;

    private final Map<Tile, Pace[]> tiles;
    private final Pace[] city;
    private final DwellTotals dwells;
    private final boolean dwellsEnough;
    private final ZoneId zone;
    private final String version;
    private final EtaWindows windows;

    private TravelTimeModel(Map<Tile, Pace[]> tiles, Pace[] city, DwellTotals dwells, boolean dwellsEnough,
                            ZoneId zone, String version, EtaWindows windows) {
        this.tiles = tiles;
        this.city = city;
        this.dwells = dwells;
        this.dwellsEnough = dwellsEnough;
        this.zone = zone;
        this.version = version;
        this.windows = windows;
    }

    /** A model with no stop visits to go by: planned dwells are taken as they are. */
    public static TravelTimeModel build(Map<Tile, PaceHistogram[]> histograms, ZoneId zone, String version,
                                        int minSamples) {
        return build(histograms, DwellTotals.NONE, zone, version, minSamples);
    }

    /**
     * @param histograms traversal paces per tile, one histogram per {@link HourBucket}
     * @param dwells     time really spent at stops, against the plan, over the same days
     * @throws IllegalArgumentException if there are no traversals at all
     */
    public static TravelTimeModel build(Map<Tile, PaceHistogram[]> histograms, DwellTotals dwells, ZoneId zone,
                                        String version, int minSamples) {
        if (minSamples < 1) {
            throw new IllegalArgumentException("A pace needs at least one traversal, not " + minSamples);
        }
        histograms.forEach((tile, hours) -> {
            if (hours.length != HourBucket.COUNT) {
                throw new IllegalArgumentException(tile.id() + " has " + hours.length + " hour buckets, not "
                        + HourBucket.COUNT);
            }
        });
        PaceHistogram[] cityHours = new PaceHistogram[HourBucket.COUNT];
        for (int b = 0; b < HourBucket.COUNT; b++) {
            cityHours[b] = new PaceHistogram();
        }
        PaceHistogram cityAll = new PaceHistogram();
        histograms.values().forEach(hours -> {
            for (int b = 0; b < HourBucket.COUNT; b++) {
                cityHours[b].addAll(hours[b]);
                cityAll.addAll(hours[b]);
            }
        });
        if (cityAll.count() == 0) {
            throw new IllegalArgumentException("No traversals to build a model from");
        }

        Pace[] city = new Pace[HourBucket.COUNT];
        double[] cityRatio = new double[HourBucket.COUNT];
        Pace cityOverall = Pace.of(cityAll, Source.CITY);
        for (int b = 0; b < HourBucket.COUNT; b++) {
            city[b] = cityHours[b].count() >= minSamples ? Pace.of(cityHours[b], Source.CITY) : cityOverall;
            cityRatio[b] = city[b].meanSecondsPerKm() / cityOverall.meanSecondsPerKm();
        }

        Map<Tile, Pace[]> tiles = new HashMap<>();
        histograms.forEach((tile, hours) -> {
            PaceHistogram all = new PaceHistogram();
            for (PaceHistogram hour : hours) {
                all.addAll(hour);
            }
            if (all.count() < minSamples) {
                return; // the city's pace serves this tile
            }
            Pace usual = Pace.of(all, Source.TILE);
            Pace[] paces = new Pace[HourBucket.COUNT];
            for (int b = 0; b < HourBucket.COUNT; b++) {
                paces[b] = hours[b].count() >= minSamples
                        ? Pace.of(hours[b], Source.TILE)
                        : usual.scaled(cityRatio[b], Source.TILE_SCALED);
            }
            tiles.put(tile, paces);
        });
        boolean dwellsEnough = dwells.visits() >= minSamples && dwells.plannedSeconds() > 0;
        return new TravelTimeModel(Collections.unmodifiableMap(tiles), city, dwells, dwellsEnough, zone, version,
                null);
    }

    /** The same model with these delivery windows, or with none if {@code windows} is null. */
    public TravelTimeModel withWindows(EtaWindows windows) {
        return new TravelTimeModel(tiles, city, dwells, dwellsEnough, zone, version, windows);
    }

    @Override
    public Pace pace(Tile tile, int bucket) {
        Pace[] paces = tiles.get(tile);
        return paces != null ? paces[bucket] : city[bucket];
    }

    /** Tiles with history of their own, each with a pace per hour bucket. */
    public Map<Tile, Pace[]> tiles() {
        return tiles;
    }

    /** The whole city's pace per hour bucket. */
    public Pace[] city() {
        return city.clone();
    }

    /** The stop visits behind {@link #dwellFactor()}. */
    public DwellTotals dwells() {
        return dwells;
    }

    /** Whether there were enough stop visits for {@link #dwellFactor()} to come from them, rather than be 1. */
    public boolean hasDwellFactor() {
        return dwellsEnough;
    }

    @Override
    public double dwellFactor() {
        return dwellsEnough ? dwells.ratio() : 1;
    }

    @Override
    public EtaWindows windows() {
        return windows;
    }

    @Override
    public ZoneId zone() {
        return zone;
    }

    @Override
    public String version() {
        return version;
    }
}
