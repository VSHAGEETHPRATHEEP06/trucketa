package io.github.vshageethpratheep06.trucketa.history;

import java.time.Clock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.ExponentialBackOff;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class HistoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(HistoryApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * A batch that cannot be stored, because the database is down, is retried with back-off (2 s, growing to 30 s)
     * until it can be. Its fixes wait in Kafka meanwhile; skipping them would lose them from the history for good.
     */
    @Bean
    DefaultErrorHandler retryUntilStored() {
        return new DefaultErrorHandler(new ExponentialBackOff());
    }
}
