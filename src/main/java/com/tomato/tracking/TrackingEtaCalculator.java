package com.tomato.tracking;

import com.tomato.location.GeoMath;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderStatus;

/**
 * Computes remaining trip ETA based on order phase and live rider position.
 */
public final class TrackingEtaCalculator {

    private TrackingEtaCalculator() {}

    public static long computeRemainingEtaSeconds(
            OrderEntity order,
            double riderLat,
            double riderLng,
            Double riderSpeedKmh,
            double defaultSpeedKmh
    ) {
        double speed = (riderSpeedKmh != null && riderSpeedKmh > 0.0) ? riderSpeedKmh : defaultSpeedKmh;
        double remainingMeters;
        if (order.getStatus() == OrderStatus.PICKED_UP) {
            // Rider is heading directly from current position to customer
            remainingMeters = GeoMath.haversineDistanceMeters(
                    riderLat, riderLng, order.getDeliveryLat(), order.getDeliveryLng()
            );
        } else {
            // Rider is heading to restaurant pickup, then to customer delivery
            double toPickup = GeoMath.haversineDistanceMeters(
                    riderLat, riderLng, order.getPickupLat(), order.getPickupLng()
            );
            double toDelivery = GeoMath.haversineDistanceMeters(
                    order.getPickupLat(), order.getPickupLng(), order.getDeliveryLat(), order.getDeliveryLng()
            );
            remainingMeters = toPickup + toDelivery;
        }
        return GeoMath.estimateEtaSeconds(remainingMeters, speed);
    }
}
