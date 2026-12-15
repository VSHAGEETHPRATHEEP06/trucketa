package io.github.vshageethpratheep06.trucketa.traveltimes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.stereotype.Component;

import io.github.vshageethpratheep06.trucketa.contracts.HourPace;
import io.github.vshageethpratheep06.trucketa.contracts.PaceSource;
import io.github.vshageethpratheep06.trucketa.contracts.SegmentTravelTimes;
import io.github.vshageethpratheep06.trucketa.contracts.StopDwell;
import io.github.vshageethpratheep06.trucketa.contracts.TrustedContracts;
import io.github.vshageethpratheep06.trucketa.contracts.WindowBin;
import io.github.vshageethpratheep06.trucketa.contracts.WindowCalibration;
import io.github.vshageethpratheep06.trucketa.travel.EtaWindows;
import io.github.vshageethpratheep06.trucketa.travel.Pace;
import io.github.vshageethpratheep06.trucketa.travel.Tile;
import io.github.vshageethpratheep06.trucketa.travel.TravelTimeModel;

/**
 * Publishes a build of the model to the {@code segment-travel-times} topic: a record for every tile with history of
 * its own, then the city's, with how much longer than planned stops took (ADR 0016), all in one transaction. A reader never sees part of a build, and once it has a build's
 * city record it has all of the build's tiles (ADR 0015). A tile that had history of its own in an earlier build but
 * not in this one keeps its old record, which readers ignore because its version is not the city's.
 */
@Component
class ModelPublisher {

    /** The segment id of the city's record. */
    static final String CITY = "city";
    /** Fixed, so a second run at the same time fences the first instead of interleaving with it. */
    static final String TRANSACTIONAL_ID = "travel-times";

    private final KafkaProperties kafka;
    private final TravelTimesProperties properties;

    ModelPublisher(KafkaProperties kafka, TravelTimesProperties properties) {
        this.kafka = kafka;
        this.properties = properties;
        TrustedContracts.install(); // before a producer creates its Avro serializer
    }

    /** The records of a build, in the order they are published: the tiles by id, then the city. */
    static List<SegmentTravelTimes> records(TravelTimeModel model, Instant builtAt) {
        List<SegmentTravelTimes> records = new ArrayList<>();
        model.tiles().entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(Tile::id)))
                .forEach(tile -> records.add(record(tile.getKey().id(), tile.getValue(), model, builtAt)));
        SegmentTravelTimes city = record(CITY, model.city(), model, builtAt);
        if (model.hasDwellFactor()) {
            city.setDwell(new StopDwell(model.dwells().visits(), model.dwellFactor()));
        }
        EtaWindows windows = model.windows();
        if (windows != null) {
            city.setWindows(new WindowCalibration(windows.coverage(), windows.bins().stream()
                    .map(bin -> new WindowBin(bin.fromMinutes(), bin.predictions(), bin.startSeconds(),
                            bin.endSeconds()))
                    .toList()));
        }
        records.add(city);
        return records;
    }

    void publish(List<SegmentTravelTimes> records) {
        Map<String, Object> config = kafka.buildProducerProperties();
        config.put(ProducerConfig.TRANSACTIONAL_ID_CONFIG, TRANSACTIONAL_ID);
        try (Producer<String, SegmentTravelTimes> producer = new KafkaProducer<>(config)) {
            producer.initTransactions();
            producer.beginTransaction();
            try {
                for (SegmentTravelTimes record : records) {
                    producer.send(new ProducerRecord<>(properties.topic(), record.getSegmentId(), record));
                }
                producer.commitTransaction();
            } catch (KafkaException e) {
                try {
                    producer.abortTransaction();
                } catch (KafkaException abortFailed) { // fenced: the next run's producer aborts it
                    e.addSuppressed(abortFailed);
                }
                throw e;
            }
        }
    }

    private static SegmentTravelTimes record(String segmentId, Pace[] paces, TravelTimeModel model,
                                             Instant builtAt) {
        return SegmentTravelTimes.newBuilder()
                .setSegmentId(segmentId)
                .setModelVersion(model.version())
                .setZone(model.zone().getId())
                .setBuiltAt(builtAt)
                .setHours(Arrays.stream(paces).map(ModelPublisher::hour).toList())
                .build();
    }

    private static HourPace hour(Pace pace) {
        return HourPace.newBuilder()
                .setSamples(pace.samples())
                .setMeanSecondsPerKm(pace.meanSecondsPerKm())
                .setP10SecondsPerKm(pace.p10SecondsPerKm())
                .setP50SecondsPerKm(pace.p50SecondsPerKm())
                .setP90SecondsPerKm(pace.p90SecondsPerKm())
                .setSource(PaceSource.valueOf(pace.source().name()))
                .build();
    }
}
