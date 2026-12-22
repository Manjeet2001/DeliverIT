package com.tomato.order;

import com.tomato.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @Operation(summary = "Create an order idempotently (requires Idempotency-Key header)")
    public ResponseEntity<OrderDtos.OrderResponse> createOrder(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody OrderDtos.CreateOrderRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        OrderService.CreateOrderResult result = orderService.createOrder(
                CurrentUser.from(jwt), idempotencyKey, request);

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.statusCode());
        if (result.replayed()) {
            builder.header("X-Idempotent-Replay", "true");
        }
        return builder.body(result.response());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Fetch an order by ID")
    public OrderDtos.OrderResponse getOrder(
            @PathVariable("id") UUID orderId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return orderService.getOrder(orderId, CurrentUser.from(jwt));
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Transition an order through the legal state machine")
    public OrderDtos.OrderResponse updateStatus(
            @PathVariable("id") UUID orderId,
            @Valid @RequestBody OrderDtos.UpdateStatusRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return orderService.updateStatus(orderId, request, CurrentUser.from(jwt));
    }
}
