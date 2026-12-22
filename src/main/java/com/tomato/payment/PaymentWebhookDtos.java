package com.tomato.payment;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.UUID;

public final class PaymentWebhookDtos {

    private PaymentWebhookDtos() {}

    public record EventData(
            @JsonProperty("order_id") @NotNull UUID orderId,
            BigDecimal amount
    ) {}

    public record WebhookPayload(
            @NotBlank String id,
            @NotBlank String type,
            @Valid @NotNull EventData data
    ) {}

    public record WebhookResponse(
            boolean received,
            boolean duplicate,
            @JsonProperty("event_id") String eventId
    ) {}
}
