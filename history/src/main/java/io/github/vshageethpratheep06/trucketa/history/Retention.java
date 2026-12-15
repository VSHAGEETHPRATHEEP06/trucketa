package io.github.vshageethpratheep06.trucketa.history;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every hour, drops the history from before the retention period: a whole partition of fixes per day, and the stop
 * events and ETA snapshots of those days. Each instance runs it; running it again changes nothing.
 */
@Component
class Retention {

    private static final Logger log = LoggerFactory.getLogger(Retention.class);

    private final FixHistory fixes;
    private final StopEventHistory stopEvents;
    private final EtaHistory etas;
    private final HistoryProperties properties;
    private final Clock clock;

    Retention(FixHistory fixes, StopEventHistory stopEvents, EtaHistory etas, HistoryProperties properties,
              Clock clock) {
        this.fixes = fixes;
        this.stopEvents = stopEvents;
        this.etas = etas;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1H")
    void dropExpiredDays() {
        LocalDate firstDay = properties.firstDayKept(LocalDate.now(clock));
        List<LocalDate> days = fixes.dropDaysBefore(firstDay);
        int events = stopEvents.deleteBefore(firstDay);
        int snapshots = etas.deleteBefore(firstDay);
        if (!days.isEmpty() || events > 0 || snapshots > 0) {
            log.info("Kept history from {} on: dropped the fixes of {}, {} stop events and {} ETA snapshots",
                    firstDay, days, events, snapshots);
        }
        etas.forgetRoutesQuietSince(clock.instant().minus(Duration.ofHours(1)));
    }
}
