package io.github.vshageethpratheep06.trucketa.history;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The {@code fix} table's partitions: one per UTC day of device time, named {@code fix_pYYYYMMDD}. */
final class FixPartitions {

    private static final Pattern NAME = Pattern.compile("fix_p(\\d{8})");

    private FixPartitions() {
    }

    static LocalDate day(Instant deviceTime) {
        return LocalDate.ofInstant(deviceTime, ZoneOffset.UTC);
    }

    static String name(LocalDate day) {
        return "fix_p" + DateTimeFormatter.BASIC_ISO_DATE.format(day);
    }

    /** The day a partition holds, or empty if the table is not one of these partitions. */
    static Optional<LocalDate> dayOf(String tableName) {
        Matcher matcher = NAME.matcher(tableName);
        return matcher.matches()
                ? Optional.of(LocalDate.parse(matcher.group(1), DateTimeFormatter.BASIC_ISO_DATE))
                : Optional.empty();
    }

    static String create(LocalDate day) {
        return "CREATE TABLE IF NOT EXISTS %s PARTITION OF fix FOR VALUES FROM ('%s') TO ('%s')"
                .formatted(name(day), start(day), start(day.plusDays(1)));
    }

    static String drop(LocalDate day) {
        return "DROP TABLE IF EXISTS " + name(day);
    }

    static Instant start(LocalDate day) {
        return day.atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
