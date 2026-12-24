package com.tomato.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.tomato.auth.CurrentUser;
import com.tomato.common.error.ApiException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class SupportService {

    private static final Logger log = LoggerFactory.getLogger(SupportService.class);
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    );

    private final SupportTools supportTools;
    private final GroqToolCallingClient groqClient;

    public SupportService(SupportTools supportTools, GroqToolCallingClient groqClient) {
        this.supportTools = supportTools;
        this.groqClient = groqClient;
    }

    public SupportDtos.AskResponse ask(SupportDtos.AskRequest request, CurrentUser caller) {
        UUID orderId = request.orderId() != null ? request.orderId() : extractUuid(request.question());
        if (orderId == null) {
            return new SupportDtos.AskResponse(
                    "Please provide your order_id so I can look up the real-time status and ETA of your order.",
                    null, null, null, null, null, List.of(), true, false
            );
        }

        // Verify authorization & load real baseline classification up front (also guarantees zero leaked data)
        SupportDtos.DelayClassificationResponse classification = supportTools.classifyOrderDelay(orderId, caller);

        if (groqClient.isConfigured()) {
            try {
                GroqToolCallingClient.ToolLoopResult llmResult = groqClient.askWithTools(
                        request.question(),
                        orderId.toString(),
                        (toolName, args) -> invokeToolSafely(toolName, args, orderId, caller)
                );

                List<String> toolsUsed = llmResult.toolsUsed().isEmpty()
                        ? List.of("classify_delay_reason")
                        : llmResult.toolsUsed();

                if (!llmResult.answer().isBlank()) {
                    return new SupportDtos.AskResponse(
                            llmResult.answer(),
                            orderId,
                            classification.status(),
                            classification.delayReason(),
                            classification.explanation(),
                            classification.estimatedDeliveryAt(),
                            toolsUsed,
                            true,
                            true
                    );
                }
            } catch (Exception ex) {
                log.warn("Groq support call failed for order {}, falling back to grounded tool summary: {}",
                        orderId, ex.getMessage());
            }
        }

        // Grounded deterministic fallback derived strictly from live DB/Redis tool output
        return buildGroundedFallback(orderId, caller, classification);
    }

    public SupportDtos.DelayClassificationResponse classifyForOps(UUID orderId, CurrentUser caller) {
        return supportTools.classifyOrderDelay(orderId, caller);
    }

    private Map<String, Object> invokeToolSafely(String toolName, JsonNode args, UUID defaultOrderId, CurrentUser caller) {
        UUID targetId = defaultOrderId;
        String argOrderId = args.path("order_id").asText(null);
        if (argOrderId != null && !argOrderId.isBlank()) {
            try {
                targetId = UUID.fromString(argOrderId.trim());
            } catch (IllegalArgumentException ex) {
                return Map.of("error", "Invalid order_id UUID format");
            }
        }
        try {
            return supportTools.executeTool(toolName, targetId, caller);
        } catch (ApiException ex) {
            return Map.of("error", ex.getCode(), "message", ex.getMessage());
        }
    }

    private SupportDtos.AskResponse buildGroundedFallback(
            UUID orderId,
            CurrentUser caller,
            SupportDtos.DelayClassificationResponse classification
    ) {
        List<String> toolsUsed = new ArrayList<>();
        Map<String, Object> statusData = supportTools.getOrderStatus(orderId, caller);
        toolsUsed.add("get_order_status");
        Map<String, Object> riderData = supportTools.getRiderLocationAndEta(orderId, caller);
        toolsUsed.add("get_rider_location_and_eta");
        toolsUsed.add("classify_delay_reason");

        StringBuilder answer = new StringBuilder();
        answer.append("Order ").append(orderId)
                .append(" is currently ").append(classification.status()).append(". ");
        answer.append(classification.explanation()).append(".");

        Object etaMinutes = riderData.get("eta_minutes");
        Instant eta = classification.estimatedDeliveryAt();
        if (etaMinutes != null) {
            answer.append(" Estimated delivery is in about ").append(etaMinutes).append(" minute(s).");
            Object etaIso = riderData.get("estimated_delivery_at");
            if (etaIso != null) {
                eta = Instant.parse(etaIso.toString());
            }
        } else if (Boolean.TRUE.equals(riderData.get("rider_assigned"))
                && Boolean.FALSE.equals(riderData.get("rider_online"))) {
            answer.append(" The assigned rider is currently offline (no ping in the last 60 seconds).");
        } else if ("PENDING".equals(statusData.get("payment_status"))) {
            answer.append(" Payment status is PENDING.");
        }

        return new SupportDtos.AskResponse(
                answer.toString(),
                orderId,
                classification.status(),
                classification.delayReason(),
                classification.explanation(),
                eta,
                toolsUsed,
                true,
                false
        );
    }

    private static UUID extractUuid(String text) {
        if (text == null) return null;
        Matcher matcher = UUID_PATTERN.matcher(text);
        if (!matcher.find()) return null;
        try {
            return UUID.fromString(matcher.group());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
