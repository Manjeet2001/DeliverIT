package com.tomato.dispatch;

import java.time.Instant;
import java.util.UUID;

/**
 * Published after a rider atomically accepts an order offer so realtime tracking (M5)
 * can immediately push rider assignment and ETA updates over SSE.
 */
public record OrderAssignedEvent(
        UUID orderId,
        UUID riderId,
        Instant estimatedDeliveryAt,
        Instant assignedAt
) {}
