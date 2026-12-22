package com.tomato.order;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.common.error.ApiException;
import org.junit.jupiter.api.Test;

class OrderStateMachineTest {

    @Test
    void allowsHappyPathWhenGuardsAreSatisfied() {
        assertThatCode(() -> OrderStateMachine.validateTransition(
                OrderStatus.PLACED, OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED, false)).doesNotThrowAnyException();
        assertThatCode(() -> OrderStateMachine.validateTransition(
                OrderStatus.ACCEPTED, OrderStatus.READY, PaymentStatus.SUCCEEDED, false)).doesNotThrowAnyException();
        assertThatCode(() -> OrderStateMachine.validateTransition(
                OrderStatus.READY, OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, true)).doesNotThrowAnyException();
        assertThatCode(() -> OrderStateMachine.validateTransition(
                OrderStatus.PICKED_UP, OrderStatus.DELIVERED, PaymentStatus.SUCCEEDED, true)).doesNotThrowAnyException();
    }

    @Test
    void rejectsAcceptBeforePaymentSucceeded() {
        assertThatThrownBy(() -> OrderStateMachine.validateTransition(
                OrderStatus.PLACED, OrderStatus.ACCEPTED, PaymentStatus.PENDING, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("payment succeeds");
    }

    @Test
    void rejectsPickupWithoutAssignedRider() {
        assertThatThrownBy(() -> OrderStateMachine.validateTransition(
                OrderStatus.READY, OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("rider is assigned");
    }

    @Test
    void rejectsIllegalSkippingAndTerminalTransitions() {
        assertThatThrownBy(() -> OrderStateMachine.validateTransition(
                OrderStatus.PLACED, OrderStatus.READY, PaymentStatus.SUCCEEDED, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Cannot transition");

        assertThatThrownBy(() -> OrderStateMachine.validateTransition(
                OrderStatus.DELIVERED, OrderStatus.CANCELLED, PaymentStatus.SUCCEEDED, true))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Cannot transition");

        assertThatThrownBy(() -> OrderStateMachine.validateTransition(
                OrderStatus.PICKED_UP, OrderStatus.CANCELLED, PaymentStatus.SUCCEEDED, true))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Cannot transition");
    }
}
