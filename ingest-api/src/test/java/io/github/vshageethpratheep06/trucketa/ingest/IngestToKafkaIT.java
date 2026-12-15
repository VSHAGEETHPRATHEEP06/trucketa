package io.github.vshageethpratheep06.trucketa.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.github.vshageethpratheep06.trucketa.contracts.GpsPing;

/** HTTP in, real Kafka broker out. Schema Registry is replaced by Confluent's in-memory mock. */
@SpringBootTest(properties = "spring.kafka.producer.properties.schema.registry.url=" + IngestToKafkaIT.REGISTRY)
@AutoConfigureMockMvc
@Testcontainers
class IngestToKafkaIT {

    static final String REGISTRY = "mock://ingest-it";

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0");

    @Autowired
    MockMvc mvc;

    @BeforeAll
    static void createTopic() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("gps-raw", 6, (short) 1))).all().get();
        }
    }

    @Test
    void anAcceptedFixIsOnGpsRawKeyedByItsRoute() throws Exception {
        Instant deviceTime = Instant.now().minusSeconds(5).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        mvc.perform(post("/v1/pings").contentType(MediaType.APPLICATION_JSON).content("""
                        {"pings":[{"pingId":"it-1","routeId":"R-IT-1","truckId":"T-IT-1",
                                   "deviceTime":"%s","lat":6.9271,"lon":79.8612,"speedMps":9.5}]}
                        """.formatted(deviceTime)))
                .andExpect(status().isAccepted());

        List<ConsumerRecord<String, GpsPing>> records = readAll("gps-raw", Duration.ofSeconds(15));

        assertThat(records).singleElement().satisfies(r -> {
            assertThat(r.key()).isEqualTo("R-IT-1");
            assertThat(r.value().getPingId()).isEqualTo("it-1");
            assertThat(r.value().getDeviceTime()).isEqualTo(deviceTime);
        });
    }

    private static List<ConsumerRecord<String, GpsPing>> readAll(String topic, Duration timeout) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "ingest-it",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class,
                "schema.registry.url", REGISTRY,
                "specific.avro.reader", true);
        List<ConsumerRecord<String, GpsPing>> records = new ArrayList<>();
        try (KafkaConsumer<String, GpsPing> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + timeout.toNanos();
            while (records.isEmpty() && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(250)).forEach(records::add);
            }
        }
        return records;
    }
}
