package io.github.vshageethpratheep06.trucketa.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class TrackingApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(TrackingApiApplication.class, args);
    }
}
