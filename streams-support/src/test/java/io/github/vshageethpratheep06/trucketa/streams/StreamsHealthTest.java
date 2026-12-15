package io.github.vshageethpratheep06.trucketa.streams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.kafka.streams.KafkaStreams;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

class StreamsHealthTest {

    @ParameterizedTest
    @EnumSource(value = KafkaStreams.State.class, names = {"RUNNING", "REBALANCING"})
    void upWhileProcessing(KafkaStreams.State state) {
        assertThat(StreamsHealth.of(streamsIn(state)).getStatus()).isEqualTo(Status.UP);
    }

    @ParameterizedTest
    @EnumSource(value = KafkaStreams.State.class, names = {"RUNNING", "REBALANCING"},
            mode = EnumSource.Mode.EXCLUDE)
    void downOtherwise(KafkaStreams.State state) {
        assertThat(StreamsHealth.of(streamsIn(state)).getStatus()).isEqualTo(Status.DOWN);
    }

    @Test
    void downBeforeTheClientExists() {
        assertThat(StreamsHealth.of(null).getStatus()).isEqualTo(Status.DOWN);
    }

    private static KafkaStreams streamsIn(KafkaStreams.State state) {
        KafkaStreams streams = mock(KafkaStreams.class);
        when(streams.state()).thenReturn(state);
        return streams;
    }
}
