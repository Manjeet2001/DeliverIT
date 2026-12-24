package com.tomato.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.OrderStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class SupportDtos {

    private SupportDtos() {}

    public record AskRequest(
            @JsonProperty("order_id") UUID orderId,
            @NotBlank @Size(max = 1000) String question
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AskResponse(
            String answer,
            @JsonProperty("order_id") UUID orderId,
            OrderStatus status,
            @JsonProperty("delay_reason") DelayReasonClassifier.DelayReason delayReason,
            @JsonProperty("delay_explanation") String delayExplanation,
            @JsonProperty("estimated_delivery_at") Instant estimatedDeliveryAt,
            @JsonProperty("tools_used") List<String> toolsUsed,
            boolean grounded,
            @JsonProperty("llm_used") boolean llmUsed
    ) {}

    public record DelayClassificationResponse(
            @JsonProperty("order_id") UUID orderId,
            OrderStatus status,
            @JsonProperty("delay_reason") DelayReasonClassifier.DelayReason delayReason,
            String explanation,
            @JsonProperty("estimated_delivery_at") Instant estimatedDeliveryAt,
            @JsonProperty("checked_at") Instant checkedAt
    ) {}
}
