package com.tomato.bonus;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.order.OrderEntity;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BonusLogicTest {

    @Test
    void surgeMultiplierScalesWithDemandAndClampsAtThree() {
        assertThat(SurgeService.computeMultiplier(0, 10)).isEqualTo(1.0);
        assertThat(SurgeService.computeMultiplier(5, 10)).isEqualTo(1.0);
        assertThat(SurgeService.computeMultiplier(20, 10)).isEqualTo(1.5);
        assertThat(SurgeService.computeMultiplier(100, 5)).isEqualTo(3.0);
    }

    @Test
    void surgeScoringFavorsIdleRiderOverBusyRiderDuringSpike() {
        double idleScore = SurgeService.computeWeightedScore(600.0, 0, 2.0);
        double busyCloserScore = SurgeService.computeWeightedScore(500.0, 1, 2.0);
        // busyCloserScore = 500 * (1 + 0.5) = 750 > 600
        assertThat(idleScore).isLessThan(busyCloserScore);
    }

    @Test
    void batchingChecksBothPickupAndDropoffProximity() {
        OrderEntity existing = new OrderEntity(
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100.00"),
                28.6139, 77.2090, 28.6239, 77.2190);
        OrderEntity compatible = new OrderEntity(
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("120.00"),
                28.6145, 77.2095, 28.6250, 77.2200);
        OrderEntity farDropoff = new OrderEntity(
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("120.00"),
                28.6145, 77.2095, 28.6800, 77.2900);

        assertThat(BatchingService.isRouteCompatible(existing, compatible, 800, 2000)).isTrue();
        assertThat(BatchingService.isRouteCompatible(existing, farDropoff, 800, 2000)).isFalse();
    }
}
