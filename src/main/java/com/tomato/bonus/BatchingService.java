package com.tomato.bonus;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.common.config.AppProperties;
import com.tomato.location.GeoMath;
import com.tomato.location.LocationDtos;
import com.tomato.location.RiderLocationService;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.user.RiderEntity;
import com.tomato.user.RiderRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Bonus feature: 2-order route batching.
 * Finds an already-assigned online rider carrying exactly 1 READY order (not yet picked up)
 * whose pickup and drop-off are close to the new order, still routed through the atomic
 * offer/accept flow so capacity and single-assignment invariants are never bypassed.
 */
@Service
public class BatchingService {

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationService locationService;
    private final AppProperties appProperties;

    public record ActiveBatch(
            @JsonProperty("rider_id") UUID riderId,
            @JsonProperty("active_order_count") int activeOrderCount,
            @JsonProperty("order_ids") List<UUID> orderIds
    ) {}

    public BatchingService(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            RiderLocationService locationService,
            AppProperties appProperties
    ) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.locationService = locationService;
        this.appProperties = appProperties;
    }

    public Optional<LocationDtos.NearbyRider> findBatchCandidate(
            OrderEntity newOrder,
            Set<UUID> alreadyOfferedRiderIds
    ) {
        if (!appProperties.bonus().batchingEnabled()) {
            return Optional.empty();
        }

        List<OrderEntity> assignedReadyOrders = orderRepository.findByStatusAndAssignedRiderIdIsNotNull(OrderStatus.READY);
        if (assignedReadyOrders.isEmpty()) {
            return Optional.empty();
        }

        double maxPickupM = appProperties.bonus().batchMaxPickupDistanceMeters();
        double maxDropoffM = appProperties.bonus().batchMaxDropoffDistanceMeters();

        for (OrderEntity existing : assignedReadyOrders) {
            if (existing.getId().equals(newOrder.getId())) {
                continue;
            }
            UUID riderId = existing.getAssignedRiderId();
            if (riderId == null || alreadyOfferedRiderIds.contains(riderId)) {
                continue;
            }

            if (!isRouteCompatible(existing, newOrder, maxPickupM, maxDropoffM)) {
                continue;
            }

            Optional<RiderEntity> riderOpt = riderRepository.findById(riderId);
            if (riderOpt.isEmpty()) {
                continue;
            }
            RiderEntity rider = riderOpt.get();
            // Batch strictly up to 2 orders per route and never exceed rider capacity
            if (rider.getActiveOrderCount() != 1 || rider.getActiveOrderCount() >= rider.getCapacity()) {
                continue;
            }

            Optional<LocationDtos.RiderLocationState> locOpt = locationService.getLocationIfOnline(riderId);
            if (locOpt.isEmpty()) {
                continue;
            }

            LocationDtos.RiderLocationState loc = locOpt.get();
            double riderToPickup = GeoMath.haversineDistanceMeters(
                    loc.lat(), loc.lng(), newOrder.getPickupLat(), newOrder.getPickupLng()
            );
            return Optional.of(new LocationDtos.NearbyRider(riderId, loc.lat(), loc.lng(), riderToPickup));
        }

        return Optional.empty();
    }

    public List<ActiveBatch> listActiveBatches() {
        List<RiderEntity> batchedRiders = riderRepository.findByActiveOrderCountGreaterThanEqual(2);
        if (batchedRiders.isEmpty()) {
            return List.of();
        }

        List<OrderStatus> activeStatuses = List.of(OrderStatus.READY, OrderStatus.PICKED_UP);
        List<ActiveBatch> batches = new ArrayList<>();
        for (RiderEntity rider : batchedRiders) {
            List<UUID> orderIds = orderRepository.findByAssignedRiderIdAndStatusIn(rider.getId(), activeStatuses)
                    .stream()
                    .map(OrderEntity::getId)
                    .toList();
            if (orderIds.size() >= 2) {
                batches.add(new ActiveBatch(rider.getId(), rider.getActiveOrderCount(), orderIds));
            }
        }
        return batches;
    }

    public static boolean isRouteCompatible(
            OrderEntity existingOrder,
            OrderEntity newOrder,
            double maxPickupMeters,
            double maxDropoffMeters
    ) {
        double pickupDist = GeoMath.haversineDistanceMeters(
                existingOrder.getPickupLat(), existingOrder.getPickupLng(),
                newOrder.getPickupLat(), newOrder.getPickupLng()
        );
        if (pickupDist > maxPickupMeters) {
            return false;
        }
        double dropoffDist = GeoMath.haversineDistanceMeters(
                existingOrder.getDeliveryLat(), existingOrder.getDeliveryLng(),
                newOrder.getDeliveryLat(), newOrder.getDeliveryLng()
        );
        return dropoffDist <= maxDropoffMeters;
    }
}
