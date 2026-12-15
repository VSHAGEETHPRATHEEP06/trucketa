package io.github.vshageethpratheep06.trucketa.tracking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.kafka.annotation.EnableKafkaStreams;

@SpringBootApplication
@EnableKafkaStreams
@ConfigurationPropertiesScan
public class TrackingStreamsApplication {

    public static void main(String[] args) {
        SpringApplication.run(TrackingStreamsApplication.class, args);
    }
}
