package com.tomato.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.auth.CurrentUser;
import com.tomato.common.error.ApiException;
import com.tomato.dispatch.DispatchJobEntity;
import com.tomato.dispatch.DispatchJobRepository;
import com.tomato.user.RestaurantEntity;
import com.tomato.user.RestaurantRepository;
import com.tomato.user.RiderRepository;
import com.tomato.user.Role;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            OrderStatusHistoryRepository historyRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            DispatchJobRepository dispatchJobRepository,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager,
            ApplicationEventPublisher eventPublisher
    ) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.historyRepository = historyRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.eventPublisher = eventPublisher;
    }

    public record CreateOrderResult(OrderDtos.OrderResponse response, int statusCode, boolean replayed) {}

    public CreateOrderResult createOrder(
            CurrentUser currentUser,
            String idempotencyKey,
            OrderDtos.CreateOrderRequest request
    ) {
        if (currentUser.role() != Role.CUSTOMER && !currentUser.isAdmin()) {
            throw ApiException.forbidden("FORBIDDEN", "Only customers or admins can place orders");
        }
        if (!StringUtils.hasText(idempotencyKey)) {
            throw ApiException.badRequest("MISSING_IDEMPOTENCY_KEY", "Idempotency-Key header is required");
        }
        String trimmedKey = idempotencyKey.trim();
        if (trimmedKey.length() > 255) {
            throw ApiException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must be at most 255 characters");
        }

        String requestHash = hashRequest(request);

        try {
            return transactionTemplate.execute(status ->
                    createOrderInTx(currentUser.userId(), trimmedKey, requestHash, request));
        } catch (DataIntegrityViolationException ex) {
            // Concurrent identical request won the composite PK race — replay it cleanly
            Optional<CreateOrderResult> replay = transactionTemplate.execute(status ->
                    findExistingReplay(currentUser.userId(), trimmedKey, requestHash));
            if (replay != null && replay.isPresent()) {
                return replay.get();
            }
            throw ex;
        }
    }

    private CreateOrderResult createOrderInTx(
            UUID userId,
            String idempotencyKey,
            String requestHash,
            OrderDtos.CreateOrderRequest request
    ) {
        Optional<CreateOrderResult> existing = findExistingReplay(userId, idempotencyKey, requestHash);
        if (existing.isPresent()) {
            return existing.get();
        }

        RestaurantEntity restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> ApiException.notFound("RESTAURANT_NOT_FOUND", "Restaurant not found"));

        BigDecimal total = BigDecimal.ZERO;
        for (OrderDtos.OrderItemInput item : request.items()) {
            BigDecimal lineTotal = item.unitPrice().multiply(BigDecimal.valueOf(item.quantity()));
            total = total.add(lineTotal);
        }
        total = total.setScale(2, RoundingMode.HALF_UP);

        OrderEntity order = orderRepository.save(new OrderEntity(
                userId,
                restaurant.getId(),
                total,
                restaurant.getLat(),
                restaurant.getLng(),
                request.deliveryLat(),
                request.deliveryLng()
        ));

        List<OrderItemEntity> savedItems = new ArrayList<>(request.items().size());
        for (OrderDtos.OrderItemInput item : request.items()) {
            savedItems.add(orderItemRepository.save(new OrderItemEntity(
                    order.getId(),
                    item.name().trim(),
                    item.quantity(),
                    item.unitPrice().setScale(2, RoundingMode.HALF_UP)
            )));
        }

        historyRepository.save(new OrderStatusHistoryEntity(
                order.getId(), null, OrderStatus.PLACED.name(), userId, "Order placed"
        ));

        OrderDtos.OrderResponse response = OrderDtos.OrderResponse.from(order, savedItems);
        String responseJson = serializeResponse(response);

        idempotencyKeyRepository.saveAndFlush(new IdempotencyKeyEntity(
                userId,
                idempotencyKey,
                requestHash,
                order.getId(),
                HttpStatus.CREATED.value(),
                responseJson
        ));

        return new CreateOrderResult(response, HttpStatus.CREATED.value(), false);
    }

    private Optional<CreateOrderResult> findExistingReplay(UUID userId, String idempotencyKey, String requestHash) {
        return idempotencyKeyRepository
                .findById(new IdempotencyKeyEntity.IdempotencyKeyId(userId, idempotencyKey))
                .map(record -> {
                    if (!record.getRequestHash().equals(requestHash)) {
                        throw ApiException.conflict(
                                "IDEMPOTENCY_KEY_CONFLICT",
                                "Idempotency-Key was already used with a different request payload"
                        );
                    }
                    OrderDtos.OrderResponse response = deserializeResponse(record.getResponseJson());
                    return new CreateOrderResult(response, record.getStatusCode(), true);
                });
    }

    @Transactional(readOnly = true)
    public OrderDtos.OrderResponse getOrder(UUID orderId, CurrentUser currentUser) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));
        assertCanView(order, currentUser);
        List<OrderItemEntity> items = orderItemRepository.findByOrderId(orderId);
        return OrderDtos.OrderResponse.from(order, items);
    }

    @Transactional
    public OrderDtos.OrderResponse updateStatus(
            UUID orderId,
            OrderDtos.UpdateStatusRequest request,
            CurrentUser currentUser
    ) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));

        OrderStatus current = order.getStatus();
        OrderStatus target = request.status();

        assertCanTransition(order, current, target, currentUser);
        OrderStateMachine.validateTransition(current, target, order.getPaymentStatus(), order.getAssignedRiderId() != null);

        Instant now = Instant.now();
        order.setStatus(target);

        switch (target) {
            case ACCEPTED -> order.setAcceptedAt(now);
            case READY -> {
                order.setReadyAt(now);
                // Transactional outbox: enqueue async dispatch job inside the SAME DB transaction
                dispatchJobRepository.save(new DispatchJobEntity(order.getId()));
            }
            case PICKED_UP -> order.setPickedUpAt(now);
            case DELIVERED -> {
                order.setDeliveredAt(now);
                if (order.getAssignedRiderId() != null) {
                    riderRepository.decrementActiveOrderCount(order.getAssignedRiderId());
                }
            }
            case CANCELLED -> {
                order.setCancelledAt(now);
                order.setCancellationReason(request.reason());
                dispatchJobRepository.cancelActiveJobsForOrder(order.getId());
                dispatchJobRepository.cancelPendingOffersForOrder(order.getId());
                if (order.getAssignedRiderId() != null) {
                    riderRepository.decrementActiveOrderCount(order.getAssignedRiderId());
                }
            }
            case PLACED -> throw ApiException.conflict("INVALID_STATE_TRANSITION", "Cannot transition back to PLACED");
        }

        orderRepository.save(order);
        historyRepository.save(new OrderStatusHistoryEntity(
                order.getId(),
                current.name(),
                target.name(),
                currentUser.userId(),
                request.reason()
        ));

        eventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(),
                current,
                target,
                order.getAssignedRiderId(),
                order.getEstimatedDeliveryAt(),
                now
        ));

        List<OrderItemEntity> items = orderItemRepository.findByOrderId(order.getId());
        return OrderDtos.OrderResponse.from(order, items);
    }

    private void assertCanView(OrderEntity order, CurrentUser user) {
        if (user.isAdmin()) return;
        if (user.role() == Role.CUSTOMER && order.getCustomerId().equals(user.userId())) return;
        if (user.role() == Role.RESTAURANT && order.getRestaurantId().equals(user.restaurantId())) return;
        if (user.role() == Role.RIDER && order.getAssignedRiderId() != null
                && order.getAssignedRiderId().equals(user.riderId())) return;
        throw ApiException.forbidden("FORBIDDEN", "You do not have access to this order");
    }

    private void assertCanTransition(
            OrderEntity order,
            OrderStatus current,
            OrderStatus target,
            CurrentUser user
    ) {
        if (user.isAdmin()) return;

        boolean isOwningCustomer = user.role() == Role.CUSTOMER && order.getCustomerId().equals(user.userId());
        boolean isOwningRestaurant = user.role() == Role.RESTAURANT
                && order.getRestaurantId().equals(user.restaurantId());
        boolean isAssignedRider = user.role() == Role.RIDER
                && order.getAssignedRiderId() != null
                && order.getAssignedRiderId().equals(user.riderId());

        boolean allowed;
        if (target == OrderStatus.ACCEPTED || target == OrderStatus.READY) {
            allowed = isOwningRestaurant;
        } else if (target == OrderStatus.PICKED_UP || target == OrderStatus.DELIVERED) {
            allowed = isAssignedRider;
        } else if (target == OrderStatus.CANCELLED) {
            if (current == OrderStatus.PLACED || current == OrderStatus.ACCEPTED) {
                allowed = isOwningCustomer || isOwningRestaurant;
            } else if (current == OrderStatus.READY) {
                allowed = isOwningRestaurant;
            } else {
                allowed = false;
            }
        } else {
            allowed = false;
        }

        if (!allowed) {
            throw ApiException.forbidden("FORBIDDEN",
                    "Role " + user.role() + " is not permitted to transition this order to " + target);
        }
    }

    private String hashRequest(OrderDtos.CreateOrderRequest request) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(request.restaurantId())
                .append('|')
                .append(request.deliveryLat())
                .append('|')
                .append(request.deliveryLng());
        for (OrderDtos.OrderItemInput item : request.items()) {
            canonical.append('|')
                    .append(item.name().trim())
                    .append(':')
                    .append(item.quantity())
                    .append(':')
                    .append(item.unitPrice().setScale(2, RoundingMode.HALF_UP).toPlainString());
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    private String serializeResponse(OrderDtos.OrderResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize order response", ex);
        }
    }

    private OrderDtos.OrderResponse deserializeResponse(String json) {
        try {
            return objectMapper.readValue(json, OrderDtos.OrderResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize idempotent order response", ex);
        }
    }
}
