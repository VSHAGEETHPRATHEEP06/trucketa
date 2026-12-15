package io.github.vshageethpratheep06.trucketa.ingest.api;

import java.time.Instant;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** One GPS fix as a device sends it. */
public record PingRequest(
        @NotBlank @Size(max = 64) String pingId,
        @NotBlank @Size(max = 64) String routeId,
        @NotBlank @Size(max = 64) String truckId,
        @NotNull Instant deviceTime,
        @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
        @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lon,
        @PositiveOrZero Double speedMps,
        @DecimalMin("0.0") @DecimalMax("360.0") Double headingDeg,
        @PositiveOrZero Double accuracyM) {
}
