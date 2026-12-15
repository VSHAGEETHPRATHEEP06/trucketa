package io.github.vshageethpratheep06.trucketa.travel;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * An hour of a weekday or of a weekend day, in local time: {@value #COUNT} buckets. 0 to 23 are the hours of Monday
 * to Friday, 24 to 47 those of Saturday and Sunday. Weekdays are pooled because a few weeks of history give each
 * hour of the week only a few days of traversals, while five weekdays give five times as many (ADR 0015).
 */
public final class HourBucket {

    public static final int COUNT = 48;

    private HourBucket() {
    }

    public static int of(Instant time, ZoneId zone) {
        ZonedDateTime local = time.atZone(zone);
        DayOfWeek day = local.getDayOfWeek();
        boolean weekend = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY;
        return (weekend ? 24 : 0) + local.getHour();
    }

    public static boolean isWeekend(int bucket) {
        return bucket >= 24;
    }

    public static int hour(int bucket) {
        return bucket % 24;
    }

    /** For reports: {@code weekday 08:00}. */
    public static String label(int bucket) {
        return "%s %02d:00".formatted(isWeekend(bucket) ? "weekend" : "weekday", hour(bucket));
    }
}
