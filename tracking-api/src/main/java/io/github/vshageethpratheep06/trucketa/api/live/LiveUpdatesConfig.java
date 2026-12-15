package io.github.vshageethpratheep06.trucketa.api.live;

import java.time.Clock;
import java.util.concurrent.Executors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import io.github.vshageethpratheep06.trucketa.api.RouteStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;

@Configuration
class LiveUpdatesConfig {

    @Bean
    RedisMessageListenerContainer liveUpdatesContainer(RedisConnectionFactory redis, LiveUpdates liveUpdates) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis);
        // One thread hands the messages on, in the order Redis delivers them. By default the container starts a new
        // thread for each message, so two updates published back to back, as a batch publishes them (ADR 0021),
        // could reach a browser in either order. Virtual, so it needs no shutdown.
        container.setTaskExecutor(Executors.newSingleThreadExecutor(Thread.ofVirtual().name("live-updates").factory()));
        container.addMessageListener(liveUpdates, new PatternTopic(RouteStore.LIVE_CHANNEL_PREFIX + "*"));
        return container;
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    MeterBinder liveSubscribers(LiveUpdates liveUpdates) {
        return meters -> Gauge.builder("trucketa.live.subscribers", liveUpdates, LiveUpdates::subscriberCount)
                .description("Browsers connected to this instance's live updates")
                .register(meters);
    }
}
