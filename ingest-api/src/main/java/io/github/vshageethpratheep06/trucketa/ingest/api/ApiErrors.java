package io.github.vshageethpratheep06.trucketa.ingest.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.vshageethpratheep06.trucketa.ingest.ClockSkewException;
import io.github.vshageethpratheep06.trucketa.ingest.IngestUnavailableException;
import io.github.vshageethpratheep06.trucketa.ingest.InvalidPlanException;

/** Errors as RFC 9457 problem details. Validation errors use Spring's handler (spring.mvc.problemdetails). */
@RestControllerAdvice
class ApiErrors {

    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(ClockSkewException.class)
    ProblemDetail clockSkew(ClockSkewException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(InvalidPlanException.class)
    ProblemDetail invalidPlan(InvalidPlanException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(IngestUnavailableException.class)
    ResponseEntity<ProblemDetail> unavailable(IngestUnavailableException e) {
        log.warn("Batch rejected: {}", e.getCause().toString());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "2")
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()));
    }
}
