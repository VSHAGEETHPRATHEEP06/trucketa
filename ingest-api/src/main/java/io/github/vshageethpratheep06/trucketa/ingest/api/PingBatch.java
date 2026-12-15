package io.github.vshageethpratheep06.trucketa.ingest.api;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Devices upload fixes in batches: live fixes, or a backlog after a connectivity gap. */
public record PingBatch(@NotEmpty @Size(max = 500) List<@Valid @NotNull PingRequest> pings) {
}
