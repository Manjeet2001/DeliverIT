package com.tomato.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {}

    public record OrderItemInput(
            @NotBlank @Size(max = 255) String name,
            @Min(1) int quantity,
            @JsonProperty("unit_price") @NotNull @DecimalMin("0.00") BigDecimal unitPrice
    ) {}

    public record CreateOrderRequest(
            @JsonProperty("restaurant_id") @NotNull UUID restaurantId,
            @Valid @NotEmpty List<OrderItemInput> items,
            @JsonProperty("delivery_lat") @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double deliveryLat,
            @JsonProperty("delivery_lng") @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double deliveryLng
    ) {}

    public record UpdateStatusRequest(
            @NotNull OrderStatus status,
            @Size(max = 500) String reason
    ) {}

    public record OrderItemResponse(
            UUID id,
            String name,
            int quantity,
            @JsonProperty("unit_price") BigDecimal unitPrice
    ) {}

    public record OrderResponse(
            UUID id,
            OrderStatus status,
            BigDecimal total,
            @JsonProperty("payment_status") PaymentStatus paymentStatus,
            @JsonProperty("customer_id") UUID customerId,
            @JsonProperty("restaurant_id") UUID restaurantId,
            @JsonProperty("assigned_rider_id") UUID assignedRiderId,
            @JsonProperty("pickup_lat") double pickupLat,
            @JsonProperty("pickup_lng") double pickupLng,
            @JsonProperty("delivery_lat") double deliveryLat,
            @JsonProperty("delivery_lng") double deliveryLng,
            @JsonProperty("estimated_delivery_at") Instant estimatedDeliveryAt,
            @JsonProperty("cancellation_reason") String cancellationReason,
            List<OrderItemResponse> items,
            @JsonProperty("placed_at") Instant placedAt,
            @JsonProperty("accepted_at") Instant acceptedAt,
            @JsonProperty("ready_at") Instant readyAt,
            @JsonProperty("picked_up_at") Instant pickedUpAt,
            @JsonProperty("delivered_at") Instant deliveredAt,
            @JsonProperty("cancelled_at") Instant cancelledAt
    ) {
        public static OrderResponse from(OrderEntity order, List<OrderItemEntity> items) {
            return new OrderResponse(
                    order.getId(),
                    order.getStatus(),
                    order.getTotal(),
                    order.getPaymentStatus(),
                    order.getCustomerId(),
                    order.getRestaurantId(),
                    order.getAssignedRiderId(),
                    order.getPickupLat(),
                    order.getPickupLng(),
                    order.getDeliveryLat(),
                    order.getDeliveryLng(),
                    order.getEstimatedDeliveryAt(),
                    order.getCancellationReason(),
                    items.stream()
                            .map(i -> new OrderItemResponse(i.getId(), i.getName(), i.getQuantity(), i.getUnitPrice()))
                            .toList(),
                    order.getPlacedAt(),
                    order.getAcceptedAt(),
                    order.getReadyAt(),
                    order.getPickedUpAt(),
                    order.getDeliveredAt(),
                    order.getCancelledAt()
            );
        }
    }
}
