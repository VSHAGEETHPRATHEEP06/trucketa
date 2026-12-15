package io.github.vshageethpratheep06.trucketa.simulator.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

class SeedsTest {

    @Test
    void consecutiveSeedsGiveFirstDrawsSpreadOverTheRange() {
        double[] firstDraws = LongStream.rangeClosed(1, 100)
                .mapToDouble(seed -> new Random(Seeds.scramble(seed)).nextDouble())
                .sorted()
                .toArray();

        // Unscrambled, these 100 first draws all fall within about 0.01 of each other.
        assertThat(firstDraws[0]).isLessThan(0.1);
        assertThat(firstDraws[firstDraws.length - 1]).isGreaterThan(0.9);
    }

    @Test
    void theSameSeedGivesTheSameStream() {
        assertThat(new Random(Seeds.scramble(42)).nextLong()).isEqualTo(new Random(Seeds.scramble(42)).nextLong());
    }
}
