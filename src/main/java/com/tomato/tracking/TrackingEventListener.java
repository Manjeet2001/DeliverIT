package com.tomato.tracking;

import com.tomato.common.config.AppProperties;
import com.tomato.dispatch.OrderAssignedEvent;
import com.tomato.location.LocationDtos;
import com.tomato.location.RiderLocationService;
import com.tomato.location.RiderLocationUpdatedEvent;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.order.OrderStatusChangedEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class TrackingEventListener {

    private static final List<OrderStatus> TRACKABLE_STATUSES = List.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final TrackingHub trackingHub;
    private final OrderRepository orderRepository;
    private final RiderLocationService locationService;
    private final AppProperties appProperties;

    public TrackingEventListener(
            TrackingHub trackingHub,
            OrderRepository orderRepository,
            RiderLocationService locationService,
            AppProperties appProperties
    ) {
        this.trackingHub = trackingHub;
        this.orderRepository = orderRepository;
        this.locationService = locationService;
        this.appProperties = appProperties;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        Double lat = null;
        Double lng = null;
        Double speedKmh = null;
        Double heading = null;
        Long etaSeconds = null;
        Instant eta = event.estimatedDeliveryAt();

        if (event.assignedRiderId() != null && TRACKABLE_STATUSES.contains(event.toStatus())) {
            Optional<LocationDtos.RiderLocationState> locOpt =
                    locationService.getLocationIfOnline(event.assignedRiderId());
            Optional<OrderEntity> orderOpt = orderRepository.findById(event.orderId());
            if (locOpt.isPresent() && orderOpt.isPresent()) {
                LocationDtos.RiderLocationState loc = locOpt.get();
                lat = loc.lat();
                lng = loc.lng();
                speedKmh = loc.speedKmh();
                heading = loc.heading();
                etaSeconds = TrackingEtaCalculator.computeRemainingEtaSeconds(
                        orderOpt.get(), lat, lng, speedKmh, appProperties.location().avgRiderSpeedKmh()
                );
                eta = event.changedAt().plusSeconds(etaSeconds);
            }
        } else if (eta != null) {
            etaSeconds = Math.max(0L, Duration.between(event.changedAt(), eta).getSeconds());
        }

        trackingHub.publish(new TrackingDtos.TrackingEventPayload(
                "status",
                event.orderId(),
                event.toStatus(),
                event.assignedRiderId(),
                lat,
                lng,
                speedKmh,
                heading,
                etaSeconds,
                eta,
                event.changedAt()
        ));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderAssigned(OrderAssignedEvent event) {
        Double lat = null;
        Double lng = null;
        Double speedKmh = null;
        Double heading = null;
        Long etaSeconds = event.estimatedDeliveryAt() != null
                ? Math.max(0L, Duration.between(event.assignedAt(), event.estimatedDeliveryAt()).getSeconds())
                : null;
        Instant eta = event.estimatedDeliveryAt();

        Optional<LocationDtos.RiderLocationState> locOpt = locationService.getLocationIfOnline(event.riderId());
        if (locOpt.isPresent()) {
            LocationDtos.RiderLocationState loc = locOpt.get();
            lat = loc.lat();
            lng = loc.lng();
            speedKmh = loc.speedKmh();
            heading = loc.heading();
        }

        trackingHub.publish(new TrackingDtos.TrackingEventPayload(
                "assignment",
                event.orderId(),
                OrderStatus.READY,
                event.riderId(),
                lat,
                lng,
                speedKmh,
                heading,
                etaSeconds,
                eta,
                event.assignedAt()
        ));
    }

    @EventListener
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        List<OrderEntity> activeOrders =
                orderRepository.findByAssignedRiderIdAndStatusIn(event.riderId(), TRACKABLE_STATUSES);
        if (activeOrders.isEmpty()) {
            return;
        }

        double defaultSpeed = appProperties.location().avgRiderSpeedKmh();
        for (OrderEntity order : activeOrders) {
            long etaSeconds = TrackingEtaCalculator.computeRemainingEtaSeconds(
                    order, event.lat(), event.lng(), event.speedKmh(), defaultSpeed
            );
            Instant eta = event.updatedAt().plusSeconds(etaSeconds);
            trackingHub.publish(new TrackingDtos.TrackingEventPayload(
                    "location",
                    order.getId(),
                    order.getStatus(),
                    event.riderId(),
                    event.lat(),
                    event.lng(),
                    event.speedKmh(),
                    event.heading(),
                    etaSeconds,
                    eta,
                    event.updatedAt()
            ));
        }
    }
}
