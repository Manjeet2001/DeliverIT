package com.tomato.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.config.AppProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Lightweight, dependency-free OpenAI-compatible tool-calling client for Groq.
 */
@Component
public class GroqToolCallingClient {

    private static final Logger log = LoggerFactory.getLogger(GroqToolCallingClient.class);
    private static final int MAX_TOOL_ROUNDS = 4;

    private static final String SYSTEM_PROMPT = """
            You are Tomato's customer support assistant for food delivery orders.
            STRICT GROUNDING RULES:
            - ALWAYS call the provided tools to read real order status, timeline, rider location/ETA, and delay reason before answering.
            - NEVER invent, guess, or fabricate any order status, timestamp, rider location, ETA, or delay reason.
            - If a tool returns an error or missing data, state that clearly and honestly.
            - Keep answers concise, clear, and helpful for the customer.
            """;

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public record ToolLoopResult(String answer, List<String> toolsUsed) {}

    public GroqToolCallingClient(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public boolean isConfigured() {
        String key = appProperties.ai().apiKey();
        return StringUtils.hasText(key) && !key.startsWith("your_");
    }

    public ToolLoopResult askWithTools(
            String question,
            String orderIdHint,
            BiFunction<String, JsonNode, Map<String, Object>> toolExecutor
    ) {
        String url = normalizeCompletionsUrl(appProperties.ai().baseUrl());
        String model = appProperties.ai().model();
        String apiKey = appProperties.ai().apiKey();

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        String userContent = orderIdHint != null
                ? "Order ID: " + orderIdHint + "\nQuestion: " + question
                : question;
        messages.add(Map.of("role", "user", "content", userContent));

        List<Map<String, Object>> toolSpecs = buildToolDefinitions();
        List<String> toolsUsed = new ArrayList<>();

        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("temperature", 0.0);
            body.put("messages", messages);
            body.put("tools", toolSpecs);
            body.put("tool_choice", "auto");

            JsonNode responseJson = restClient.post()
                    .uri(url)
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            if (responseJson == null || !responseJson.has("choices") || responseJson.get("choices").isEmpty()) {
                throw new IllegalStateException("Empty response from Groq API");
            }

            JsonNode assistantMessage = responseJson.get("choices").get(0).get("message");
            JsonNode toolCalls = assistantMessage.get("tool_calls");

            if (toolCalls == null || !toolCalls.isArray() || toolCalls.isEmpty()) {
                String content = assistantMessage.path("content").asText("").trim();
                return new ToolLoopResult(content, toolsUsed);
            }

            // Append assistant message containing tool_calls
            messages.add(objectMapper.convertValue(assistantMessage, new TypeReference<Map<String, Object>>() {}));

            for (JsonNode toolCall : toolCalls) {
                String callId = toolCall.path("id").asText();
                String toolName = toolCall.path("function").path("name").asText();
                String rawArgs = toolCall.path("function").path("arguments").asText("{}");
                JsonNode args = parseArgs(rawArgs);

                toolsUsed.add(toolName);
                Map<String, Object> toolOutput = toolExecutor.apply(toolName, args);

                Map<String, Object> toolMessage = new LinkedHashMap<>();
                toolMessage.put("role", "tool");
                toolMessage.put("tool_call_id", callId);
                toolMessage.put("name", toolName);
                toolMessage.put("content", toJson(toolOutput));
                messages.add(toolMessage);
            }
        }

        log.warn("Groq tool-calling loop hit max rounds ({})", MAX_TOOL_ROUNDS);
        throw new IllegalStateException("AI assistant exceeded maximum tool-calling rounds");
    }

    private JsonNode parseArgs(String rawArgs) {
        try {
            return objectMapper.readTree(rawArgs);
        } catch (JsonProcessingException ex) {
            return objectMapper.createObjectNode();
        }
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{\"error\":\"serialization_failed\"}";
        }
    }

    private List<Map<String, Object>> buildToolDefinitions() {
        return List.of(
                toolDef("get_order_status",
                        "Returns the exact current status, payment status, total, assigned rider ID, ETA, and lifecycle timestamps for an order."),
                toolDef("get_order_timeline",
                        "Returns the chronological status transition history for an order."),
                toolDef("get_rider_location_and_eta",
                        "Returns the assigned rider's live online status, coordinates, and recalculated ETA if available."),
                toolDef("classify_delay_reason",
                        "Classifies the operational reason an order is delayed (if any) using real order state and dispatch history.")
        );
    }

    private Map<String, Object> toolDef(String name, String description) {
        Map<String, Object> orderIdProp = Map.of(
                "type", "string",
                "description", "The UUID of the order to inspect"
        );
        Map<String, Object> parameters = Map.of(
                "type", "object",
                "properties", Map.of("order_id", orderIdProp),
                "required", List.of("order_id")
        );
        Map<String, Object> fn = Map.of(
                "name", name,
                "description", description,
                "parameters", parameters
        );
        return Map.of("type", "function", "function", fn);
    }

    static String normalizeCompletionsUrl(String baseUrl) {
        String trimmed = (baseUrl == null || baseUrl.isBlank())
                ? "https://api.groq.com/openai"
                : baseUrl.trim().replaceAll("/+$", "");
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        if (trimmed.endsWith("/v1")) {
            return trimmed + "/chat/completions";
        }
        return trimmed + "/v1/chat/completions";
    }
}
