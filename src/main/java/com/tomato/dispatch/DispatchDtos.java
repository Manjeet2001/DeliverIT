package com.tomato.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class DispatchDtos {

    private DispatchDtos() {}

    /**
     * Exact test-hook item format required by GET /api/riders/:id/offers:
     *   {"offers": [{"offer_id": "...", "order_id": "..."}]}
     */
    public record OfferSummary(
            @JsonProperty("offer_id") UUID offerId,
            @JsonProperty("order_id") UUID orderId
    ) {}

    public record RiderOffersResponse(List<OfferSummary> offers) {}

    public record AcceptOfferResponse(
            @JsonProperty("offer_id") UUID offerId,
            @JsonProperty("order_id") UUID orderId,
            @JsonProperty("rider_id") UUID riderId,
            String status,
            @JsonProperty("estimated_delivery_at") Instant estimatedDeliveryAt
    ) {}
}
