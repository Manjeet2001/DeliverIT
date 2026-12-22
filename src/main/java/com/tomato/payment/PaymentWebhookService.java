package com.tomato.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.config.AppProperties;
import com.tomato.common.error.ApiException;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.PaymentStatus;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentWebhookService {

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final PaymentEventRepository paymentEventRepository;
    private final OrderRepository orderRepository;

    public PaymentWebhookService(
            AppProperties appProperties,
            ObjectMapper objectMapper,
            Validator validator,
            PaymentEventRepository paymentEventRepository,
            OrderRepository orderRepository
    ) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.paymentEventRepository = paymentEventRepository;
        this.orderRepository = orderRepository;
    }

    @Transactional
    public PaymentWebhookDtos.WebhookResponse handleWebhook(String signatureHeader, byte[] rawBody) {
        // 1. Verify HMAC-SHA256 signature on exact raw bytes + replay timestamp window
        long signatureTimestamp = WebhookSignatureVerifier.verifyAndExtractTimestamp(
                signatureHeader,
                rawBody,
                appProperties.payment().webhookSecret(),
                appProperties.payment().replayWindowSeconds(),
                Instant.now()
        );

        // 2. Parse & validate JSON payload after signature verification
        PaymentWebhookDtos.WebhookPayload payload = parseAndValidate(rawBody);

        // 3. Lock target order and verify it exists
        OrderEntity order = orderRepository.findByIdForUpdate(payload.data().orderId())
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found for payment webhook"));

        // 4. Atomic idempotent event insert (ON CONFLICT DO NOTHING prevents duplicate processing)
        int inserted = paymentEventRepository.insertIfAbsent(
                payload.id(),
                order.getId(),
                payload.type(),
                payload.data().amount(),
                new String(rawBody, StandardCharsets.UTF_8),
                signatureTimestamp
        );
        if (inserted == 0) {
            return new PaymentWebhookDtos.WebhookResponse(true, true, payload.id());
        }

        // 5. Apply payment state change (unlocks ACCEPTED transition; never auto-accepts)
        if ("payment.succeeded".equals(payload.type())) {
            if (payload.data().amount() != null && payload.data().amount().compareTo(order.getTotal()) != 0) {
                throw ApiException.badRequest("PAYMENT_AMOUNT_MISMATCH",
                        "Webhook payment amount does not match order total");
            }
            order.setPaymentStatus(PaymentStatus.SUCCEEDED);
            orderRepository.save(order);
        } else if ("payment.failed".equals(payload.type())) {
            if (order.getPaymentStatus() == PaymentStatus.PENDING) {
                order.setPaymentStatus(PaymentStatus.FAILED);
                orderRepository.save(order);
            }
        }

        return new PaymentWebhookDtos.WebhookResponse(true, false, payload.id());
    }

    private PaymentWebhookDtos.WebhookPayload parseAndValidate(byte[] rawBody) {
        PaymentWebhookDtos.WebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, PaymentWebhookDtos.WebhookPayload.class);
        } catch (IOException ex) {
            throw ApiException.badRequest("MALFORMED_JSON", "Invalid payment webhook JSON payload");
        }

        Set<ConstraintViolation<PaymentWebhookDtos.WebhookPayload>> violations = validator.validate(payload);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .collect(Collectors.joining(", "));
            throw ApiException.badRequest("VALIDATION_ERROR", "Invalid payment webhook payload: " + message);
        }
        return payload;
    }
}
