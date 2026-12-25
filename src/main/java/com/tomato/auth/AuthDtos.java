package com.tomato.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.user.Role;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {}

    public record RegisterRequest(
            @NotBlank @Email String email,
            @NotBlank @Size(min = 8, max = 100) String password,
            @NotNull Role role,
            @JsonProperty("restaurant_name") String restaurantName,
            @DecimalMin("-85.05112878") @DecimalMax("85.05112878") Double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") Double lng,
            @JsonProperty("rider_capacity") @Min(1) Integer riderCapacity
    ) {}

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AuthResponse(
            @JsonProperty("user_id") UUID userId,
            String email,
            Role role,
            String token,
            @JsonProperty("rider_id") UUID riderId,
            @JsonProperty("restaurant_id") UUID restaurantId
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MeResponse(
            @JsonProperty("user_id") UUID userId,
            String email,
            Role role,
            @JsonProperty("rider_id") UUID riderId,
            @JsonProperty("restaurant_id") UUID restaurantId
    ) {}
}
