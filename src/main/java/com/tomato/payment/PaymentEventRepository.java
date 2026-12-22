package com.tomato.payment;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentEventRepository extends JpaRepository<PaymentEventEntity, String> {

    @Modifying
    @Query(value = "INSERT INTO payment_events (event_id, order_id, event_type, amount, payload_json, signature_timestamp, received_at) "
            + "VALUES (:eventId, :orderId, :eventType, :amount, :payloadJson, :signatureTimestamp, now()) "
            + "ON CONFLICT (event_id) DO NOTHING", nativeQuery = true)
    int insertIfAbsent(
            @Param("eventId") String eventId,
            @Param("orderId") UUID orderId,
            @Param("eventType") String eventType,
            @Param("amount") BigDecimal amount,
            @Param("payloadJson") String payloadJson,
            @Param("signatureTimestamp") long signatureTimestamp
    );
}
