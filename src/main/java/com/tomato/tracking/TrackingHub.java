package com.tomato.tracking;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.order.OrderStatus;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Manages active SSE emitters per order and bridges updates across Redis Pub/Sub
 * so live tracking works both on a single instance and across multiple replicas.
 */
@Component
public class TrackingHub {

    private static final Logger log = LoggerFactory.getLogger(TrackingHub.class);
    public static final String CHANNEL_PREFIX = "order:track:";
    private static final long SSE_TIMEOUT_MS = 30L * 60L * 1000L;

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public TrackingHub(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public SseEmitter subscribe(UUID orderId, TrackingDtos.TrackingEventPayload initialSnapshot) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        emittersByOrder.computeIfAbsent(orderId, ignored -> new CopyOnWriteArrayList<>()).add(emitter);

        emitter.onCompletion(() -> removeEmitter(orderId, emitter));
        emitter.onTimeout(() -> {
            removeEmitter(orderId, emitter);
            emitter.complete();
        });
        emitter.onError(ex -> removeEmitter(orderId, emitter));

        sendToEmitter(orderId, emitter, initialSnapshot);
        if (isTerminal(initialSnapshot.status())) {
            emitter.complete();
            removeEmitter(orderId, emitter);
        }
        return emitter;
    }

    /**
     * Publishes an event to Redis Pub/Sub; all instances (including this one) receive
     * it via RedisTrackingConfig and push it to locally connected SSE subscribers.
     */
    public void publish(TrackingDtos.TrackingEventPayload payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            redisTemplate.convertAndSend(CHANNEL_PREFIX + payload.orderId(), json);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize tracking event for order {}: {}", payload.orderId(), ex.getMessage());
        } catch (Exception ex) {
            // Fallback to local delivery if Redis Pub/Sub momentarily hiccups
            log.warn("Redis Pub/Sub publish failed for order {}, delivering locally: {}", payload.orderId(), ex.getMessage());
            deliverLocally(payload.orderId(), payload);
        }
    }

    public void handleRedisMessage(String channel, String rawJson) {
        if (!channel.startsWith(CHANNEL_PREFIX)) {
            return;
        }
        String orderIdStr = channel.substring(CHANNEL_PREFIX.length());
        UUID orderId;
        try {
            orderId = UUID.fromString(orderIdStr);
        } catch (IllegalArgumentException ex) {
            return;
        }
        if (!emittersByOrder.containsKey(orderId)) {
            return;
        }
        try {
            TrackingDtos.TrackingEventPayload payload =
                    objectMapper.readValue(rawJson, TrackingDtos.TrackingEventPayload.class);
            deliverLocally(orderId, payload);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to deserialize tracking Pub/Sub payload on {}: {}", channel, ex.getMessage());
        }
    }

    void deliverLocally(UUID orderId, TrackingDtos.TrackingEventPayload payload) {
        List<SseEmitter> emitters = emittersByOrder.get(orderId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        boolean terminal = isTerminal(payload.status());
        for (SseEmitter emitter : emitters) {
            boolean sent = sendToEmitter(orderId, emitter, payload);
            if (sent && terminal) {
                emitter.complete();
                removeEmitter(orderId, emitter);
            }
        }
    }

    /**
     * Periodic SSE comment heartbeat keeps reverse proxies (e.g. Render) from closing idle streams.
     */
    @Scheduled(fixedDelay = 25000)
    public void sendHeartbeats() {
        emittersByOrder.forEach((orderId, emitters) -> {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (IOException | IllegalStateException ex) {
                    removeEmitter(orderId, emitter);
                }
            }
        });
    }

    private boolean sendToEmitter(UUID orderId, SseEmitter emitter, TrackingDtos.TrackingEventPayload payload) {
        try {
            emitter.send(SseEmitter.event()
                    .name(payload.type())
                    .data(payload));
            return true;
        } catch (IOException | IllegalStateException ex) {
            removeEmitter(orderId, emitter);
            return false;
        }
    }

    private void removeEmitter(UUID orderId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByOrder.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                emittersByOrder.remove(orderId, list);
            }
        }
    }

    private static boolean isTerminal(OrderStatus status) {
        return status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED;
    }
}
