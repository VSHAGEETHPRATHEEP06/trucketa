package io.github.vshageethpratheep06.trucketa.streams;

import java.util.Map;

import org.apache.avro.specific.SpecificRecord;
import org.apache.kafka.common.serialization.Serde;

import io.confluent.kafka.serializers.AbstractKafkaSchemaSerDeConfig;
import io.confluent.kafka.streams.serdes.avro.SpecificAvroSerde;
import io.github.vshageethpratheep06.trucketa.contracts.TrustedContracts;

public final class AvroSerdes {

    private AvroSerdes() {
    }

    /** A value serde backed by Schema Registry. Tests pass a {@code mock://} URL instead of a real registry. */
    public static <T extends SpecificRecord> Serde<T> valueSerde(String schemaRegistryUrl) {
        TrustedContracts.install();
        SpecificAvroSerde<T> serde = new SpecificAvroSerde<>();
        serde.configure(Map.of(AbstractKafkaSchemaSerDeConfig.SCHEMA_REGISTRY_URL_CONFIG, schemaRegistryUrl), false);
        return serde;
    }
}
