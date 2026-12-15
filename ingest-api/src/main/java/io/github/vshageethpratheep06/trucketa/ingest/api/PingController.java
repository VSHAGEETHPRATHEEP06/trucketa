package io.github.vshageethpratheep06.trucketa.ingest.api;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.vshageethpratheep06.trucketa.ingest.PingPublisher;

@RestController
@RequestMapping("/v1/pings")
class PingController {

    private final PingPublisher publisher;

    PingController(PingPublisher publisher) {
        this.publisher = publisher;
    }

    /**
     * 202 means every fix in the batch is durably on gps-raw. Any failure rejects the whole batch
     * and the device resends it; the duplicates that can cause are removed downstream by pingId.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    IngestResult ingest(@Valid @RequestBody PingBatch batch) {
        return new IngestResult(publisher.publish(batch.pings()));
    }
}
