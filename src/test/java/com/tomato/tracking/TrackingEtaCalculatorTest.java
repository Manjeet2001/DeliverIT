package com.tomato.tracking;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.order.OrderEntity;
import com.tomato.order.OrderStatus;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class TrackingEtaCalculatorTest {

    @Test
    void readyOrderIncludesPickupPlusDeliveryLeg() {
        // pickup = (28.6139, 77.2090), delivery = (28.6239, 77.2090) (~1.11 km)
        OrderEntity order = new OrderEntity(
                java.util.UUID.randomUUID(),
                java.util.UUID.randomUUID(),
                new BigDecimal("199.00"),
                28.6139, 77.2090,
                28.6239, 77.2090
        );
        order.setStatus(OrderStatus.READY);

        // rider is ~1.11 km south of pickup
        long etaReady = TrackingEtaCalculator.computeRemainingEtaSeconds(
                order, 28.6039, 77.2090, 25.0, 25.0);

        order.setStatus(OrderStatus.PICKED_UP);
        // rider now at pickup, only ~1.11 km left to delivery
        long etaPickedUp = TrackingEtaCalculator.computeRemainingEtaSeconds(
                order, 28.6139, 77.2090, 25.0, 25.0);

        assertThat(etaReady).isGreaterThan(etaPickedUp);
        assertThat(etaPickedUp).isBetween(180L, 240L);
    }

    @Test
    void fallsBackToDefaultSpeedWhenRiderSpeedMissing() {
        OrderEntity order = new OrderEntity(
                java.util.UUID.randomUUID(),
                java.util.UUID.randomUUID(),
                new BigDecimal("100.00"),
                28.6139, 77.2090,
                28.6239, 77.2090
        );
        order.setStatus(OrderStatus.PICKED_UP);

        long etaWithNull = TrackingEtaCalculator.computeRemainingEtaSeconds(
                order, 28.6139, 77.2090, null, 25.0);
        long etaWithDefault = TrackingEtaCalculator.computeRemainingEtaSeconds(
                order, 28.6139, 77.2090, 25.0, 25.0);

        assertThat(etaWithNull).isEqualTo(etaWithDefault);
    }
}
