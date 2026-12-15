package io.github.vshageethpratheep06.trucketa.notifier.config;

import java.time.Clock;

import org.apache.kafka.streams.StreamsBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;
import org.springframework.kafka.config.StreamsBuilderFactoryBeanConfigurer;

import io.github.vshageethpratheep06.trucketa.notification.Notifier;
import io.github.vshageethpratheep06.trucketa.notifier.topology.NotifierTopology;
import io.github.vshageethpratheep06.trucketa.streams.StreamsHealth;
import io.github.vshageethpratheep06.trucketa.streams.ThreadRecovery;

@Configuration
class NotifierTopologyConfig {

    @Autowired
    void defineTopology(StreamsBuilder builder,
                        NotifierProperties properties,
                        @Value("${spring.kafka.streams.properties.schema.registry.url}") String schemaRegistryUrl) {
        NotifierTopology.define(builder, properties.topics(), schemaRegistryUrl,
                new Notifier(properties.settings()), properties.retention(), properties.firstStartLookback());
    }

    // Static: the Streams factory bean applies every configurer when it is created, and this class itself
    // needs that factory's StreamsBuilder, so an instance method here would be a circular dependency.
    @Bean
    static StreamsBuilderFactoryBeanConfigurer threadRecovery(NotifierProperties properties) {
        return factoryBean -> factoryBean.setStreamsUncaughtExceptionHandler(new ThreadRecovery(
                properties.maxThreadReplacements(), properties.threadReplacementWindow(), Clock.systemUTC()));
    }

    @Bean(StreamsHealth.BEAN)
    StreamsHealth kafkaStreamsHealthIndicator(StreamsBuilderFactoryBean streams) {
        return new StreamsHealth(streams);
    }
}
