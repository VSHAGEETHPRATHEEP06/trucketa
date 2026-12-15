package io.github.vshageethpratheep06.trucketa.simulator.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Congestion in the simulated city: the two patterns every city has. Near the centre trucks drive slower, and on
 * weekdays they are slower still in the morning and evening rush hours (local time). A truck drives at its own
 * speed times {@link #speedFactor}.
 *
 * <p>This is what travel-time history has to learn, so it is stated plainly: the slowdown grows linearly from
 * nothing at {@code radiusM} from the centre to {@code offPeakSlowdown} (or {@code rushSlowdown} in a rush hour) at
 * the centre itself. Rush hours are 07:00 to 09:30 and 16:30 to 19:00, Monday to Friday.
 *
 * @param centre          the most congested point
 * @param radiusM         no slowdown at this distance from the centre or beyond; 0 turns traffic off
 * @param zone            local time, for the rush hours
 * @param offPeakSlowdown share of a truck's speed lost at the centre outside rush hours, from 0 to 1
 * @param rushSlowdown    the same in a rush hour
 */
public record Traffic(GeoPoint centre, double radiusM, ZoneId zone, double offPeakSlowdown, double rushSlowdown) {

    private static final LocalTime MORNING_FROM = LocalTime.of(7, 0);
    private static final LocalTime MORNING_TO = LocalTime.of(9, 30);
    private static final LocalTime EVENING_FROM = LocalTime.of(16, 30);
    private static final LocalTime EVENING_TO = LocalTime.of(19, 0);

    public Traffic {
        if (offPeakSlowdown < 0 || offPeakSlowdown >= 1 || rushSlowdown < 0 || rushSlowdown >= 1) {
            throw new IllegalArgumentException("A slowdown is a share of speed, at least 0 and below 1");
        }
    }

    /** No congestion anywhere: every truck drives at its own speed. */
    public static Traffic none() {
        return new Traffic(new GeoPoint(0, 0), 0, ZoneId.of("UTC"), 0, 0);
    }

    /**
     * A city centre where trucks lose 30% of their speed, and 60% in a weekday rush hour, easing off to nothing
     * 5 km out.
     */
    public static Traffic city(GeoPoint centre, ZoneId zone) {
        return new Traffic(centre, 5000, zone, 0.3, 0.6);
    }

    /** The share of its own speed a truck can drive at this place and time: 1 away from the centre. */
    public double speedFactor(GeoPoint at, Instant time) {
        if (radiusM <= 0) {
            return 1;
        }
        double weight = Math.max(0, 1 - centre.distanceTo(at) / radiusM);
        return weight == 0 ? 1 : 1 - weight * (isRushHour(time) ? rushSlowdown : offPeakSlowdown);
    }

    public boolean isRushHour(Instant time) {
        ZonedDateTime local = time.atZone(zone);
        DayOfWeek day = local.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
            return false;
        }
        LocalTime t = local.toLocalTime();
        return within(t, MORNING_FROM, MORNING_TO) || within(t, EVENING_FROM, EVENING_TO);
    }

    private static boolean within(LocalTime t, LocalTime from, LocalTime to) {
        return !t.isBefore(from) && t.isBefore(to);
    }
}
