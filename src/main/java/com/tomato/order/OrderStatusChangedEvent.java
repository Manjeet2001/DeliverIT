package com.tomato.order;

import java.time.Instant;
import java.util.UUID;

/**
 * Published when an order transitions to a new status so realtime tracking (M5)
 * can emit SSE updates strictly after transaction commit.
 */
public record OrderStatusChangedEvent(
        UUID orderId,
        OrderStatus fromStatus,
        OrderStatus toStatus,
        UUID assignedRiderId,
        Instant estimatedDeliveryAt,
        Instant changedAt
) {}
