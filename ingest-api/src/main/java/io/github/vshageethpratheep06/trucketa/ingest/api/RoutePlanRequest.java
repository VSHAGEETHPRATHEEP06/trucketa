package io.github.vshageethpratheep06.trucketa.ingest.api;

import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** The planned route for one truck on one day, as a planning system sends it. */
public record RoutePlanRequest(
        @NotBlank @Size(max = 64) String routeId,
        @NotBlank @Size(max = 64) String truckId,
        @Min(1) Integer version,
        @NotNull LocalDate serviceDate,
        @NotNull @Valid Point depot,
        @NotEmpty @Size(max = 200) List<@Valid @NotNull Stop> stops,
        Boolean returnsToDepot,
        @NotNull @Positive @DecimalMax("40.0") Double plannedSpeedMps) {

    public record Point(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lon) {
    }

    public record Stop(
            @NotBlank @Size(max = 64) String stopId,
            @NotNull @Min(0) Integer sequence,
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lon,
            @Min(0) @Max(14_400) Integer plannedDwellSeconds) {
    }
}
