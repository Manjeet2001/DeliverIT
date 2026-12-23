package com.tomato.location;

import java.time.Instant;
import java.util.UUID;

/**
 * Internal Spring application event published when a rider submits a fresh location ping.
 * Consumed by the realtime tracking gateway (M5) to push live SSE updates and recalculated ETAs.
 */
public record RiderLocationUpdatedEvent(
        UUID riderId,
        double lat,
        double lng,
        Double speedKmh,
        Double heading,
        Instant updatedAt
) {}
