package com.tomato.tracking;

import com.tomato.auth.CurrentUser;
import com.tomato.common.config.AppProperties;
import com.tomato.common.error.ApiException;
import com.tomato.location.LocationDtos;
import com.tomato.location.RiderLocationService;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.user.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Realtime Tracking")
public class TrackingController {

    private final OrderRepository orderRepository;
    private final RiderLocationService locationService;
    private final TrackingHub trackingHub;
    private final AppProperties appProperties;

    public TrackingController(
            OrderRepository orderRepository,
            RiderLocationService locationService,
            TrackingHub trackingHub,
            AppProperties appProperties
    ) {
        this.orderRepository = orderRepository;
        this.locationService = locationService;
        this.trackingHub = trackingHub;
        this.appProperties = appProperties;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Subscribe to live SSE updates (status, assignment, rider location, ETA) for an order. Supports Authorization Bearer header or ?token=<jwt> for browser EventSource.")
    public SseEmitter trackOrder(
            @PathVariable("id") UUID orderId,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletResponse response
    ) {
        CurrentUser user = CurrentUser.from(jwt);
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));
        assertCanTrack(order, user);

        // Disable buffering on reverse proxies (Nginx / Render) so SSE events flush immediately
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");

        TrackingDtos.TrackingEventPayload snapshot = buildSnapshot(order);
        return trackingHub.subscribe(orderId, snapshot);
    }

    private TrackingDtos.TrackingEventPayload buildSnapshot(OrderEntity order) {
        Instant now = Instant.now();
        Double lat = null;
        Double lng = null;
        Double speedKmh = null;
        Double heading = null;
        Long etaSeconds = null;
        Instant eta = order.getEstimatedDeliveryAt();

        if (order.getAssignedRiderId() != null
                && (order.getStatus() == OrderStatus.READY || order.getStatus() == OrderStatus.PICKED_UP)) {
            Optional<LocationDtos.RiderLocationState> locOpt =
                    locationService.getLocationIfOnline(order.getAssignedRiderId());
            if (locOpt.isPresent()) {
                LocationDtos.RiderLocationState loc = locOpt.get();
                lat = loc.lat();
                lng = loc.lng();
                speedKmh = loc.speedKmh();
                heading = loc.heading();
                etaSeconds = TrackingEtaCalculator.computeRemainingEtaSeconds(
                        order, lat, lng, speedKmh, appProperties.location().avgRiderSpeedKmh()
                );
                eta = now.plusSeconds(etaSeconds);
            }
        }
        if (etaSeconds == null && eta != null) {
            etaSeconds = Math.max(0L, Duration.between(now, eta).getSeconds());
        }

        return new TrackingDtos.TrackingEventPayload(
                "snapshot",
                order.getId(),
                order.getStatus(),
                order.getAssignedRiderId(),
                lat,
                lng,
                speedKmh,
                heading,
                etaSeconds,
                eta,
                now
        );
    }

    private void assertCanTrack(OrderEntity order, CurrentUser user) {
        if (user.isAdmin()) return;
        if (user.role() == Role.CUSTOMER && order.getCustomerId().equals(user.userId())) return;
        if (user.role() == Role.RESTAURANT && order.getRestaurantId().equals(user.restaurantId())) return;
        if (user.role() == Role.RIDER && order.getAssignedRiderId() != null
                && order.getAssignedRiderId().equals(user.riderId())) return;
        throw ApiException.forbidden("FORBIDDEN", "You do not have access to track this order");
    }
}
