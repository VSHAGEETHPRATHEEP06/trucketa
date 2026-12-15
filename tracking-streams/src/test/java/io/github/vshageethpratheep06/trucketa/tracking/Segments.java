package io.github.vshageethpratheep06.trucketa.tracking;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import io.github.vshageethpratheep06.trucketa.contracts.HourPace;
import io.github.vshageethpratheep06.trucketa.contracts.PaceSource;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.travel.HourBucket;

/** Segment travel-time records, as the nightly job publishes them. */
public final class Segments {

    public static final String CITY = "city";

    private Segments() {
    }

    /** A record with the same pace in every hour bucket. */
    public static SegmentTravelTimes uniform(String segmentId, String version, double secondsPerKm) {
        List<HourPace> hours = new ArrayList<>(HourBucket.COUNT);
        for (int b = 0; b < HourBucket.COUNT; b++) {
            hours.add(new HourPace(50L, secondsPerKm, secondsPerKm * 0.8, secondsPerKm, secondsPerKm * 1.3,
                    segmentId.equals(CITY) ? PaceSource.CITY : PaceSource.TILE));
        }
        return SegmentTravelTimes.newBuilder()
                .setSegmentId(segmentId)
                .setModelVersion(version)
                .setZone("Asia/Colombo")
                .setBuiltAt(Instant.parse("2026-12-11T20:00:00Z"))
                .setHours(hours)
                .build();
    }
}
