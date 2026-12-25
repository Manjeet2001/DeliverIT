package com.tomato.location;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;

public final class LocationDtos {

    private LocationDtos() {}

    public record LocationPingRequest(
            @NotNull @DecimalMin("-85.05112878") @DecimalMax("85.05112878") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            @JsonProperty("speed_kmh") @DecimalMin("0.0") @DecimalMax("150.0") Double speedKmh,
            @DecimalMin("0.0") @DecimalMax("360.0") Double heading
    ) {}

    public record LocationPingResponse(
            @JsonProperty("rider_id") UUID riderId,
            double lat,
            double lng,
            String status,
            @JsonProperty("recorded_at") Instant recordedAt
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RiderLocationState(
            @JsonProperty("rider_id") UUID riderId,
            double lat,
            double lng,
            @JsonProperty("speed_kmh") Double speedKmh,
            Double heading,
            @JsonProperty("updated_at") Instant updatedAt
    ) {}

    public record NearbyRider(
            UUID riderId,
            double lat,
            double lng,
            double distanceMeters
    ) {}
}
