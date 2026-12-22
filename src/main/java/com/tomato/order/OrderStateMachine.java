package com.tomato.order;

import com.tomato.common.error.ApiException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure state machine enforcing legal order lifecycle transitions and guards.
 */
public final class OrderStateMachine {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED_TRANSITIONS.put(OrderStatus.PLACED, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.ACCEPTED, EnumSet.of(OrderStatus.READY, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.READY, EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED));
        ALLOWED_TRANSITIONS.put(OrderStatus.PICKED_UP, EnumSet.of(OrderStatus.DELIVERED));
        ALLOWED_TRANSITIONS.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED_TRANSITIONS.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));
    }

    private OrderStateMachine() {}

    public static void validateTransition(
            OrderStatus current,
            OrderStatus target,
            PaymentStatus paymentStatus,
            boolean hasAssignedRider
    ) {
        Set<OrderStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(current, Set.of());
        if (!allowed.contains(target)) {
            throw ApiException.conflict(
                    "INVALID_STATE_TRANSITION",
                    "Cannot transition order from " + current + " to " + target
            );
        }

        if (current == OrderStatus.PLACED && target == OrderStatus.ACCEPTED
                && paymentStatus != PaymentStatus.SUCCEEDED) {
            throw ApiException.conflict(
                    "PAYMENT_REQUIRED",
                    "Order cannot be accepted until payment succeeds"
            );
        }

        if (current == OrderStatus.READY && target == OrderStatus.PICKED_UP && !hasAssignedRider) {
            throw ApiException.conflict(
                    "RIDER_NOT_ASSIGNED",
                    "Order cannot be picked up before a rider is assigned"
            );
        }
    }

    public static boolean isAllowed(OrderStatus current, OrderStatus target) {
        return ALLOWED_TRANSITIONS.getOrDefault(current, Set.of()).contains(target);
    }
}
