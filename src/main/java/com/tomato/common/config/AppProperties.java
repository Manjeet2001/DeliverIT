package com.tomato.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Payment payment,
        Eval eval,
        Dispatch dispatch,
        Location location,
        Ai ai,
        RateLimit ratelimit,
        Bonus bonus
) {
    public record Jwt(
            String secret,
            String issuer,
            long ttlSeconds
    ) {}

    public record Payment(
            String webhookSecret,
            long replayWindowSeconds
    ) {}

    public record Eval(
            boolean enabled
    ) {}

    public record Dispatch(
            long offerTimeoutSeconds,
            double radiusKm,
            long workerPollIntervalMs,
            int maxAttempts,
            long retryBackoffSeconds
    ) {}

    public record Location(
            long offlineAfterSeconds,
            long sweeperIntervalMs,
            double avgRiderSpeedKmh
    ) {}

    public record Ai(
            String apiKey,
            String baseUrl,
            String model
    ) {}

    public record RateLimit(
            boolean enabled,
            int defaultRequestsPerMinute,
            int supportRequestsPerMinute
    ) {}

    public record Bonus(
            boolean batchingEnabled,
            double batchMaxPickupDistanceMeters,
            double batchMaxDropoffDistanceMeters,
            boolean surgeEnabled
    ) {}
}
