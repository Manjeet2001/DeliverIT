package com.tomato.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Minimal JPA entity mapped to payment_events (keeps Hibernate ddl-auto: validate happy).
 */
@Entity
@Table(name = "payment_events")
class PaymentEventEntity {

    @Id
    @Column(name = "event_id", nullable = false)
    private String eventId;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @Column(name = "amount", precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    private String payloadJson;

    @Column(name = "signature_timestamp", nullable = false)
    private long signatureTimestamp;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    protected PaymentEventEntity() {}

    public String getEventId() {
        return eventId;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public String getEventType() {
        return eventType;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getPayloadJson() {
        return payloadJson;
    }

    public long getSignatureTimestamp() {
        return signatureTimestamp;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }
}
