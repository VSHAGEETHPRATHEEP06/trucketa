package io.github.vshageethpratheep06.trucketa.travel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class EtaWindowsTest {

    private static final Instant NOW = Instant.parse("2026-12-12T04:00:00Z");

    @Test
    void aWindowRunsBetweenTheConformalRanksOfTheSortedErrors() {
        EtaErrors errors = new EtaErrors(0);
        for (int error = 1; error <= 99; error++) {
            errors.add(60, error);
        }

        EtaWindows windows = errors.windows(0.9, 20);

        // Of 99 sorted errors: the floor(100 x 0.05) = 5th to the ceil(100 x 0.95) = 95th, which hold 91 of them.
        assertThat(windows.bins()).containsExactly(new EtaWindows.Bin(0, 99, 5, 95));
        assertThat(windows.coverage()).isEqualTo(0.9);
    }

    @Test
    void theFewestErrorsAWindowCanComeFromAreTheEndsOfTheRange() {
        EtaErrors errors = new EtaErrors(0);
        for (int error = 1; error <= 19; error++) {
            errors.add(60, error);
        }

        assertThat(errors.windows(0.9, 19).bins()).containsExactly(new EtaWindows.Bin(0, 19, 1, 19));
        assertThatIllegalArgumentException().isThrownBy(() -> errors.windows(0.9, 18))
                .withMessageContaining("too few");
    }

    @Test
    void eachHorizonGetsAWindowOfItsOwn() {
        EtaErrors errors = new EtaErrors(0, 10);
        for (int i = -50; i <= 50; i++) {
            errors.add(5 * 60, i);          // 5 min ahead: within 50 s
            errors.add(20 * 60, 10 * i);    // 20 min ahead: within 500 s
        }

        EtaWindows windows = errors.windows(0.9, 20);

        // Of 101 sorted errors: the floor(102 x 0.05) = 5th to the ceil(102 x 0.95) = 97th.
        assertThat(windows.bins()).containsExactly(new EtaWindows.Bin(0, 101, -46, 46),
                new EtaWindows.Bin(10, 101, -460, 460));
        assertThat(windows.bin(9 * 60 + 59).fromMinutes()).isZero();
        assertThat(windows.bin(10 * 60).fromMinutes()).isEqualTo(10);
        assertThat(windows.bin(3 * 3600).fromMinutes()).isEqualTo(10);
    }

    @Test
    void binsWithTooFewErrorsArePooledWithTheOnesAfterThemAndTheFarEndWithTheLastGroup() {
        EtaErrors errors = new EtaErrors(0, 5, 10, 15);
        add(errors, 1, 30);     // 0 to 5 min: enough
        add(errors, 6, 5);      // 5 to 10: too few on its own
        add(errors, 11, 30);    // 10 to 15: enough with the 5 before it
        add(errors, 16, 3);     // from 15: too few, and nothing after it

        EtaWindows windows = errors.windows(0.9, 20);

        assertThat(windows.bins()).extracting(EtaWindows.Bin::fromMinutes, EtaWindows.Bin::predictions)
                .containsExactly(tuple(0, 30L), tuple(5, 38L));
    }

    @Test
    void noWindowsUntilThereAreEnoughErrorsInAll() {
        EtaErrors errors = new EtaErrors();
        add(errors, 1, 19);

        assertThat(errors.windows(0.9, 20)).isNull();
        assertThat(errors.predictions()).isEqualTo(19);
    }

    @Test
    void onErrorsLikeTheCalibrationOnesAWindowHoldsTheCoverageItWasCalibratedFor() {
        Random random = new Random(17);
        EtaErrors errors = new EtaErrors(0);
        for (int i = 0; i < 1000; i++) {
            errors.add(60, lateMostly(random));
        }
        EtaWindows.Bin bin = errors.windows(0.9, 200).bins().getFirst();

        int early = 0;
        int late = 0;
        int trials = 100_000;
        for (int i = 0; i < trials; i++) {
            long error = Math.round(lateMostly(random));
            early += error < bin.startSeconds() ? 1 : 0;
            late += error > bin.endSeconds() ? 1 : 0;
        }

        // Skewed errors, and still about 5% on each side: nothing is assumed about their distribution.
        assertThat((double) early / trials).isBetween(0.03, 0.07);
        assertThat((double) late / trials).isBetween(0.03, 0.07);
        assertThat(1 - (double) (early + late) / trials).isBetween(0.88, 0.93);
    }

    @Test
    void aWindowNeverStartsBeforeNow() {
        EtaWindows windows = new EtaWindows(0.9, List.of(new EtaWindows.Bin(0, 100, -600, 300)));

        EtaWindows.Window soon = windows.around(NOW.plusSeconds(120), NOW);
        EtaWindows.Window later = windows.around(NOW.plusSeconds(3600), NOW);

        assertThat(soon).isEqualTo(new EtaWindows.Window(NOW, NOW.plusSeconds(420)));
        assertThat(later).isEqualTo(new EtaWindows.Window(NOW.plusSeconds(3000), NOW.plusSeconds(3900)));
    }

    @Test
    void binsMustStartAtZeroAndGoOutwards() {
        EtaWindows.Bin near = new EtaWindows.Bin(0, 100, -60, 60);
        EtaWindows.Bin far = new EtaWindows.Bin(10, 100, -300, 300);

        assertThatIllegalArgumentException().isThrownBy(() -> new EtaWindows(0.9, List.of(far)));
        assertThatIllegalArgumentException().isThrownBy(() -> new EtaWindows(0.9, List.of(near, far, near)));
        assertThatIllegalArgumentException().isThrownBy(() -> new EtaWindows(1, List.of(near)));
        assertThatIllegalArgumentException().isThrownBy(() -> new EtaWindows.Bin(0, 100, 60, -60));
    }

    /** Usually a little late, now and then very late, sometimes early: an exponential tail on one side. */
    private static double lateMostly(Random random) {
        return -60 + 300 * -Math.log(1 - random.nextDouble());
    }

    private static void add(EtaErrors errors, int minutesAhead, int count) {
        for (int i = 0; i < count; i++) {
            errors.add(minutesAhead * 60.0, i);
        }
    }
}
