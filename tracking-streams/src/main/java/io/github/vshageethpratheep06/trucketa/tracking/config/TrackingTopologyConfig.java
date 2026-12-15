package io.github.vshageethpratheep06.trucketa.tracking.config;

import java.time.Clock;

import org.apache.kafka.streams.StreamsBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;
import org.springframework.kafka.config.StreamsBuilderFactoryBeanConfigurer;

import io.github.vshageethpratheep06.trucketa.streams.StreamsHealth;
import io.github.vshageethpratheep06.trucketa.streams.ThreadRecovery;
import io.github.vshageethpratheep06.trucketa.tracking.topology.TrackingTopology;

@Configuration
class TrackingTopologyConfig {

    @Autowired
    void defineTopology(StreamsBuilder builder,
                        TrackingProperties properties,
                        @Value("${spring.kafka.streams.properties.schema.registry.url}") String schemaRegistryUrl) {
        TrackingTopology.define(builder, properties.topics(), schemaRegistryUrl, properties.resendWindow(),
                properties.arrivals().settings());
    }

    // Static: the Streams factory bean applies every configurer when it is created, and this class itself
    // needs that factory's StreamsBuilder, so an instance method here would be a circular dependency.
    @Bean
    static StreamsBuilderFactoryBeanConfigurer threadRecovery(TrackingProperties properties) {
        return factoryBean -> factoryBean.setStreamsUncaughtExceptionHandler(new ThreadRecovery(
                properties.maxThreadReplacements(), properties.threadReplacementWindow(), Clock.systemUTC()));
    }

    @Bean(StreamsHealth.BEAN)
    StreamsHealth kafkaStreamsHealthIndicator(StreamsBuilderFactoryBean streams) {
        return new StreamsHealth(streams);
    }
}
