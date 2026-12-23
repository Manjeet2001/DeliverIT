package com.tomato.tracking;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.OrderStatus;
import java.time.Instant;
import java.util.UUID;

public final class TrackingDtos {

    private TrackingDtos() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TrackingEventPayload(
            String type,
            @JsonProperty("order_id") UUID orderId,
            OrderStatus status,
            @JsonProperty("rider_id") UUID riderId,
            Double lat,
            Double lng,
            @JsonProperty("speed_kmh") Double speedKmh,
            Double heading,
            @JsonProperty("eta_seconds") Long etaSeconds,
            @JsonProperty("estimated_delivery_at") Instant estimatedDeliveryAt,
            Instant timestamp
    ) {}
}
