package com.tomato.bonus;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.common.config.AppProperties;
import com.tomato.location.RiderLocationService;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import org.springframework.stereotype.Service;

/**
 * Bonus feature: live demand/supply surge multiplier and load-balancing candidate scoring.
 */
@Service
public class SurgeService {

    private final OrderRepository orderRepository;
    private final RiderLocationService locationService;
    private final AppProperties appProperties;

    public record SurgeSnapshot(
            double multiplier,
            @JsonProperty("active_demand") long activeDemand,
            @JsonProperty("online_riders") long onlineRiders,
            @JsonProperty("surge_active") boolean surgeActive,
            @JsonProperty("computed_at") Instant computedAt
    ) {}

    public SurgeService(
            OrderRepository orderRepository,
            RiderLocationService locationService,
            AppProperties appProperties
    ) {
        this.orderRepository = orderRepository;
        this.locationService = locationService;
        this.appProperties = appProperties;
    }

    public SurgeSnapshot currentSurge() {
        long demand = orderRepository.countByStatusAndAssignedRiderIdIsNull(OrderStatus.READY);
        long supply = locationService.countOnlineRiders();
        double multiplier = computeMultiplier(demand, supply);
        return new SurgeSnapshot(multiplier, demand, supply, multiplier > 1.0, Instant.now());
    }

    public double scoreCandidate(double distanceMeters, int activeOrderCount, double surgeMultiplier) {
        if (!appProperties.bonus().surgeEnabled()) {
            return distanceMeters;
        }
        return computeWeightedScore(distanceMeters, activeOrderCount, surgeMultiplier);
    }

    public static double computeMultiplier(long unassignedReadyOrders, long onlineRiders) {
        if (unassignedReadyOrders <= 0) {
            return 1.0;
        }
        long effectiveSupply = Math.max(1L, onlineRiders);
        double ratio = (double) unassignedReadyOrders / effectiveSupply;
        double raw = 1.0 + Math.max(0.0, ratio - 1.0) * 0.5;
        double clamped = Math.min(3.0, Math.max(1.0, raw));
        return BigDecimal.valueOf(clamped).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    /**
     * During higher surge, gently penalizes riders who already carry an active order so
     * fresh orders spread evenly across free riders while still respecting proximity.
     */
    public static double computeWeightedScore(double distanceMeters, int activeOrderCount, double surgeMultiplier) {
        double loadPenalty = 0.25 * Math.max(1.0, surgeMultiplier);
        return distanceMeters * (1.0 + activeOrderCount * loadPenalty);
    }
}
