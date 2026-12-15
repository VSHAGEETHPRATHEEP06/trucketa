package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.time.Clock;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * The nightly travel-time job (ADR 0015). It runs once and exits, with code 0 once the model is published (or there
 * was nothing to build it from) and 1 if the run failed. A scheduler starts it every night.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class TravelTimesApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext context;
        try {
            context = SpringApplication.run(TravelTimesApplication.class, args);
        } catch (RuntimeException e) {
            System.exit(1); // Spring Boot has logged why, and closed the context
            return;
        }
        System.exit(SpringApplication.exit(context));
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Off in tests, which run the job themselves at the times they choose. */
    @Bean
    @ConditionalOnProperty(name = "trucketa.travel-times.run-on-startup", havingValue = "true", matchIfMissing = true)
    ApplicationRunner runTheJob(TravelTimesJob job, Clock clock) {
        return args -> job.run(clock.instant());
    }
}
