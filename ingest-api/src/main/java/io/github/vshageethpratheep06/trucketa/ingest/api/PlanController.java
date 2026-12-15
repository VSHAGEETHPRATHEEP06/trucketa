package io.github.vshageethpratheep06.trucketa.ingest.api;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.vshageethpratheep06.trucketa.ingest.PlanPublisher;

@RestController
@RequestMapping("/v1/route-plans")
class PlanController {

    private final PlanPublisher publisher;

    PlanController(PlanPublisher publisher) {
        this.publisher = publisher;
    }

    /** 202 means the plan is durably on route-plans. Sending the same plan again is harmless. */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    void submit(@Valid @RequestBody RoutePlanRequest plan) {
        publisher.publish(plan);
    }
}
