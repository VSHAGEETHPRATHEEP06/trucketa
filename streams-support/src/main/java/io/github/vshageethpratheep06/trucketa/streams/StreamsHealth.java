package io.github.vshageethpratheep06.trucketa.streams;

import org.apache.kafka.streams.KafkaStreams;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;

/**
 * Reports the Kafka Streams client's state in {@code /actuator/health}: UP while it is running or rebalancing,
 * DOWN otherwise. Without it the health check stays UP after the client has shut down, and nothing replaces
 * an instance that has stopped processing. Each app registers it as the bean {@value #BEAN}, which shows in the
 * health report as {@code kafkaStreams}.
 */
public final class StreamsHealth implements HealthIndicator {

    public static final String BEAN = "kafkaStreamsHealthIndicator";

    private final StreamsBuilderFactoryBean streams;

    public StreamsHealth(StreamsBuilderFactoryBean streams) {
        this.streams = streams;
    }

    @Override
    public Health health() {
        return of(streams.getKafkaStreams());
    }

    static Health of(KafkaStreams kafkaStreams) {
        if (kafkaStreams == null) {
            return Health.down().withDetail("state", "NOT_STARTED").build();
        }
        KafkaStreams.State state = kafkaStreams.state();
        boolean up = state == KafkaStreams.State.RUNNING || state == KafkaStreams.State.REBALANCING;
        return (up ? Health.up() : Health.down()).withDetail("state", state.name()).build();
    }
}
