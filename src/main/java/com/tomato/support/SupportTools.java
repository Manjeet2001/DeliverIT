package com.tomato.support;

import com.tomato.auth.CurrentUser;
import com.tomato.common.config.AppProperties;
import com.tomato.common.error.ApiException;
import com.tomato.dispatch.DispatchOfferRepository;
import com.tomato.dispatch.DispatchOfferStatus;
import com.tomato.location.LocationDtos;
import com.tomato.location.RiderLocationService;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.order.OrderStatusHistoryEntity;
import com.tomato.order.OrderStatusHistoryRepository;
import com.tomato.tracking.TrackingEtaCalculator;
import com.tomato.user.Role;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only tools invoked by the Groq AI agent (and fallback path) to inspect live order state.
 * Every tool enforces caller ownership so users can never query another customer's order.
 */
@Component
public class SupportTools {

    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final DispatchOfferRepository offerRepository;
    private final RiderLocationService locationService;
    private final AppProperties appProperties;

    public SupportTools(
            OrderRepository orderRepository,
            OrderStatusHistoryRepository historyRepository,
            DispatchOfferRepository offerRepository,
            RiderLocationService locationService,
            AppProperties appProperties
    ) {
        this.orderRepository = orderRepository;
        this.historyRepository = historyRepository;
        this.offerRepository = offerRepository;
        this.locationService = locationService;
        this.appProperties = appProperties;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> executeTool(String toolName, UUID orderId, CurrentUser caller) {
        return switch (toolName) {
            case "get_order_status" -> getOrderStatus(orderId, caller);
            case "get_order_timeline" -> getOrderTimeline(orderId, caller);
            case "get_rider_location_and_eta" -> getRiderLocationAndEta(orderId, caller);
            case "classify_delay_reason" -> classifyDelay(orderId, caller);
            default -> Map.of("error", "Unknown tool: " + toolName);
        };
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getOrderStatus(UUID orderId, CurrentUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", order.getId().toString());
        result.put("status", order.getStatus().name());
        result.put("payment_status", order.getPaymentStatus().name());
        result.put("total", order.getTotal());
        result.put("assigned_rider_id", order.getAssignedRiderId() == null ? null : order.getAssignedRiderId().toString());
        result.put("estimated_delivery_at", order.getEstimatedDeliveryAt() == null ? null : order.getEstimatedDeliveryAt().toString());
        result.put("placed_at", order.getPlacedAt().toString());
        result.put("accepted_at", formatInstant(order.getAcceptedAt()));
        result.put("ready_at", formatInstant(order.getReadyAt()));
        result.put("picked_up_at", formatInstant(order.getPickedUpAt()));
        result.put("delivered_at", formatInstant(order.getDeliveredAt()));
        result.put("cancelled_at", formatInstant(order.getCancelledAt()));
        result.put("cancellation_reason", order.getCancellationReason());
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getOrderTimeline(UUID orderId, CurrentUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        List<OrderStatusHistoryEntity> history = historyRepository.findByOrderIdOrderByCreatedAtAsc(order.getId());
        List<Map<String, Object>> events = history.stream().map(h -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from_status", h.getFromStatus());
            row.put("to_status", h.getToStatus());
            row.put("reason", h.getReason());
            row.put("at", h.getCreatedAt().toString());
            return row;
        }).toList();

        return Map.of(
                "order_id", order.getId().toString(),
                "current_status", order.getStatus().name(),
                "events", events
        );
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getRiderLocationAndEta(UUID orderId, CurrentUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", order.getId().toString());
        result.put("status", order.getStatus().name());

        if (order.getAssignedRiderId() == null) {
            result.put("rider_assigned", false);
            result.put("rider_online", false);
            return result;
        }

        result.put("rider_assigned", true);
        result.put("rider_id", order.getAssignedRiderId().toString());
        Optional<LocationDtos.RiderLocationState> locOpt =
                locationService.getLocationIfOnline(order.getAssignedRiderId());

        if (locOpt.isEmpty()) {
            result.put("rider_online", false);
            result.put("note", "Rider has not sent a location update in the last 60 seconds");
            return result;
        }

        LocationDtos.RiderLocationState loc = locOpt.get();
        result.put("rider_online", true);
        result.put("lat", loc.lat());
        result.put("lng", loc.lng());
        result.put("last_ping_at", formatInstant(loc.updatedAt()));

        if (order.getStatus() == OrderStatus.READY || order.getStatus() == OrderStatus.PICKED_UP) {
            long etaSeconds = TrackingEtaCalculator.computeRemainingEtaSeconds(
                    order, loc.lat(), loc.lng(), loc.speedKmh(), appProperties.location().avgRiderSpeedKmh()
            );
            result.put("eta_seconds", etaSeconds);
            result.put("eta_minutes", Math.max(1L, Math.round(etaSeconds / 60.0)));
            result.put("estimated_delivery_at", Instant.now().plusSeconds(etaSeconds).toString());
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> classifyDelay(UUID orderId, CurrentUser caller) {
        SupportDtos.DelayClassificationResponse cls = classifyOrderDelay(orderId, caller);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", cls.orderId().toString());
        result.put("status", cls.status().name());
        result.put("delay_reason", cls.delayReason().name());
        result.put("explanation", cls.explanation());
        result.put("estimated_delivery_at", formatInstant(cls.estimatedDeliveryAt()));
        result.put("checked_at", cls.checkedAt().toString());
        return result;
    }

    @Transactional(readOnly = true)
    public SupportDtos.DelayClassificationResponse classifyOrderDelay(UUID orderId, CurrentUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        boolean hasPendingOffer = offerRepository.existsByOrderIdAndStatusIn(
                order.getId(), List.of(DispatchOfferStatus.PENDING));
        long expiredOfferCount = offerRepository.countByOrderIdAndStatus(
                order.getId(), DispatchOfferStatus.EXPIRED);
        boolean riderOnline = order.getAssignedRiderId() != null
                && locationService.getLocationIfOnline(order.getAssignedRiderId()).isPresent();

        Instant now = Instant.now();
        DelayReasonClassifier.Classification classification = DelayReasonClassifier.classify(
                order, hasPendingOffer, expiredOfferCount, riderOnline, now);

        return new SupportDtos.DelayClassificationResponse(
                order.getId(),
                order.getStatus(),
                classification.reason(),
                classification.explanation(),
                order.getEstimatedDeliveryAt(),
                now
        );
    }

    private OrderEntity loadAuthorizedOrder(UUID orderId, CurrentUser caller) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));

        if (caller.isAdmin()) return order;
        if (caller.role() == Role.CUSTOMER && order.getCustomerId().equals(caller.userId())) return order;
        if (caller.role() == Role.RESTAURANT && order.getRestaurantId().equals(caller.restaurantId())) return order;
        if (caller.role() == Role.RIDER && order.getAssignedRiderId() != null
                && order.getAssignedRiderId().equals(caller.riderId())) return order;

        throw ApiException.forbidden("FORBIDDEN", "You do not have access to this order");
    }

    private static String formatInstant(Instant instant) {
        return instant == null ? null : instant.toString();
    }
}
