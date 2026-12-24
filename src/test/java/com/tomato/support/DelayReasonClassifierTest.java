package com.tomato.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.order.OrderEntity;
import com.tomato.order.OrderStatus;
import com.tomato.order.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DelayReasonClassifierTest {

    private static OrderEntity newOrder(OrderStatus status, PaymentStatus paymentStatus) {
        OrderEntity order = new OrderEntity(
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("150.00"),
                28.6139, 77.2090, 28.6239, 77.2190
        );
        order.setStatus(status);
        order.setPaymentStatus(paymentStatus);
        return order;
    }

    @Test
    void classifiesPaymentPendingWhenOrderIsPlacedWithoutPayment() {
        OrderEntity order = newOrder(OrderStatus.PLACED, PaymentStatus.PENDING);
        DelayReasonClassifier.Classification result =
                DelayReasonClassifier.classify(order, false, 0, false, Instant.now());

        assertThat(result.reason()).isEqualTo(DelayReasonClassifier.DelayReason.PAYMENT_PENDING);
    }

    @Test
    void classifiesNoRiderAvailableWhenReadyOrderHasExpiredOffers() {
        OrderEntity order = newOrder(OrderStatus.READY, PaymentStatus.SUCCEEDED);
        order.setReadyAt(Instant.now().minusSeconds(60));
        DelayReasonClassifier.Classification result =
                DelayReasonClassifier.classify(order, false, 2, false, Instant.now());

        assertThat(result.reason()).isEqualTo(DelayReasonClassifier.DelayReason.NO_RIDER_AVAILABLE);
    }

    @Test
    void classifiesRiderOfflineWhenPickedUpRiderStopsPinging() {
        OrderEntity order = newOrder(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED);
        order.setAssignedRiderId(UUID.randomUUID());
        DelayReasonClassifier.Classification result =
                DelayReasonClassifier.classify(order, false, 0, false, Instant.now());

        assertThat(result.reason()).isEqualTo(DelayReasonClassifier.DelayReason.RIDER_OFFLINE);
    }

    @Test
    void classifiesRiderEnRouteDelayWhenPastEta() {
        OrderEntity order = newOrder(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED);
        order.setAssignedRiderId(UUID.randomUUID());
        order.setEstimatedDeliveryAt(Instant.now().minusSeconds(600));
        DelayReasonClassifier.Classification result =
                DelayReasonClassifier.classify(order, false, 0, true, Instant.now());

        assertThat(result.reason()).isEqualTo(DelayReasonClassifier.DelayReason.RIDER_EN_ROUTE_DELAY);
    }

    @Test
    void normalizesGroqBaseUrlsCleanly() {
        assertThat(GroqToolCallingClient.normalizeCompletionsUrl("https://api.groq.com/openai"))
                .isEqualTo("https://api.groq.com/openai/v1/chat/completions");
        assertThat(GroqToolCallingClient.normalizeCompletionsUrl("https://api.groq.com/openai/v1/"))
                .isEqualTo("https://api.groq.com/openai/v1/chat/completions");
    }
}
