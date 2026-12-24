package com.tomato.support;

import com.tomato.order.OrderEntity;
import com.tomato.order.OrderStatus;
import com.tomato.order.PaymentStatus;
import java.time.Duration;
import java.time.Instant;

/**
 * Deterministic operational delay reason classifier derived purely from real order state,
 * timestamps, dispatch offer counts, and rider online status.
 */
public final class DelayReasonClassifier {

    public enum DelayReason {
        NONE,
        PAYMENT_PENDING,
        RESTAURANT_ACCEPT_DELAY,
        RESTAURANT_PREP_DELAY,
        NO_RIDER_AVAILABLE,
        RIDER_ASSIGNMENT_PENDING,
        RIDER_OFFLINE,
        RIDER_EN_ROUTE_DELAY,
        CANCELLED
    }

    public record Classification(DelayReason reason, String explanation) {}

    private static final long ACCEPT_THRESHOLD_SECONDS = 300;  // 5 min
    private static final long PREP_THRESHOLD_SECONDS = 1200;   // 20 min
    private static final long DISPATCH_DELAY_SECONDS = 120;    // 2 min

    private DelayReasonClassifier() {}

    public static Classification classify(
            OrderEntity order,
            boolean hasPendingOffer,
            long expiredOfferCount,
            boolean riderOnline,
            Instant now
    ) {
        OrderStatus status = order.getStatus();

        if (status == OrderStatus.CANCELLED) {
            String reason = order.getCancellationReason() != null
                    ? order.getCancellationReason()
                    : "Order was cancelled";
            return new Classification(DelayReason.CANCELLED, reason);
        }

        if (status == OrderStatus.DELIVERED) {
            if (order.getEstimatedDeliveryAt() != null
                    && order.getDeliveredAt() != null
                    && order.getDeliveredAt().isAfter(order.getEstimatedDeliveryAt().plusSeconds(300))) {
                return new Classification(DelayReason.RIDER_EN_ROUTE_DELAY,
                        "Order was delivered past its estimated delivery time");
            }
            return new Classification(DelayReason.NONE, "Order has been delivered");
        }

        if (status == OrderStatus.PLACED) {
            if (order.getPaymentStatus() != PaymentStatus.SUCCEEDED) {
                return new Classification(DelayReason.PAYMENT_PENDING,
                        "Waiting for payment confirmation before the restaurant can accept");
            }
            long waitSec = Duration.between(order.getPlacedAt(), now).getSeconds();
            if (waitSec > ACCEPT_THRESHOLD_SECONDS) {
                return new Classification(DelayReason.RESTAURANT_ACCEPT_DELAY,
                        "Payment succeeded, waiting for restaurant acceptance for " + (waitSec / 60) + " min");
            }
            return new Classification(DelayReason.NONE, "Order is placed and awaiting restaurant acceptance");
        }

        if (status == OrderStatus.ACCEPTED) {
            Instant ref = order.getAcceptedAt() != null ? order.getAcceptedAt() : order.getPlacedAt();
            long prepSec = Duration.between(ref, now).getSeconds();
            if (prepSec > PREP_THRESHOLD_SECONDS) {
                return new Classification(DelayReason.RESTAURANT_PREP_DELAY,
                        "Restaurant has been preparing the order for " + (prepSec / 60) + " min");
            }
            return new Classification(DelayReason.NONE, "Restaurant is preparing the order");
        }

        if (status == OrderStatus.READY) {
            if (order.getAssignedRiderId() == null) {
                if (hasPendingOffer) {
                    return new Classification(DelayReason.RIDER_ASSIGNMENT_PENDING,
                            "Order is ready and offered to a nearby rider awaiting acceptance");
                }
                Instant ref = order.getReadyAt() != null ? order.getReadyAt() : order.getUpdatedAt();
                long waitSec = Duration.between(ref, now).getSeconds();
                if (expiredOfferCount > 0 || waitSec > DISPATCH_DELAY_SECONDS) {
                    return new Classification(DelayReason.NO_RIDER_AVAILABLE,
                            "Order is ready; no rider has accepted yet (expired offers: " + expiredOfferCount + ")");
                }
                return new Classification(DelayReason.RIDER_ASSIGNMENT_PENDING,
                        "Order is ready and dispatch is searching for the nearest rider");
            }
            if (!riderOnline) {
                return new Classification(DelayReason.RIDER_OFFLINE,
                        "Assigned rider has not sent a location update in over 60 seconds");
            }
            if (order.getEstimatedDeliveryAt() != null && now.isAfter(order.getEstimatedDeliveryAt())) {
                return new Classification(DelayReason.RIDER_EN_ROUTE_DELAY,
                        "Assigned rider is en route to pickup but past the estimated delivery time");
            }
            return new Classification(DelayReason.NONE, "Assigned rider is heading to the restaurant for pickup");
        }

        // PICKED_UP
        if (order.getAssignedRiderId() != null && !riderOnline) {
            return new Classification(DelayReason.RIDER_OFFLINE,
                    "Rider picked up the order but has been offline for over 60 seconds");
        }
        if (order.getEstimatedDeliveryAt() != null && now.isAfter(order.getEstimatedDeliveryAt())) {
            long lateMin = Math.max(1, Duration.between(order.getEstimatedDeliveryAt(), now).toMinutes());
            return new Classification(DelayReason.RIDER_EN_ROUTE_DELAY,
                    "Rider has picked up the order and is approximately " + lateMin + " min behind ETA");
        }
        return new Classification(DelayReason.NONE, "Rider has picked up the order and is on the way");
    }
}
