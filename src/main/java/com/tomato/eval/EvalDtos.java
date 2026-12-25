package com.tomato.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public final class EvalDtos {

    private EvalDtos() {}

    public record Near(
            @NotNull @DecimalMin("-85.05112878") @DecimalMax("85.05112878") Double lat,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng
    ) {}

    public record CreateActorsRequest(
            @Min(0) @Max(500) Integer riders,
            @Min(0) @Max(500) Integer restaurants,
            @Min(0) @Max(500) Integer customers,
            @Valid @NotNull Near near,
            @JsonProperty("rider_capacity") @Min(1) @Max(20) Integer riderCapacity
    ) {
        public int riderCount() {
            return riders == null ? 0 : riders;
        }

        public int restaurantCount() {
            return restaurants == null ? 0 : restaurants;
        }

        public int customerCount() {
            return customers == null ? 0 : customers;
        }

        public int resolvedRiderCapacity() {
            return riderCapacity == null ? 2 : riderCapacity;
        }
    }

    public record RiderActor(UUID id, String token, int capacity) {}

    public record RestaurantActor(UUID id, String token) {}

    public record CustomerActor(UUID id, String token) {}

    public record CreateActorsResponse(
            List<RiderActor> riders,
            List<RestaurantActor> restaurants,
            List<CustomerActor> customers
    ) {}
}
