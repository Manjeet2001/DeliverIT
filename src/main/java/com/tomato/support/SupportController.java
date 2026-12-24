package com.tomato.support;

import com.tomato.auth.CurrentUser;
import com.tomato.common.error.ApiException;
import com.tomato.user.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@Tag(name = "AI Support & Ops")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/support/ask")
    @Operation(summary = "Ask grounded order questions (\"where is my order?\", \"why is it late?\") using live DB/Redis tool calls via Groq")
    public SupportDtos.AskResponse ask(
            @Valid @RequestBody SupportDtos.AskRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return supportService.ask(request, CurrentUser.from(jwt));
    }

    @GetMapping("/ops/orders/{id}/delay")
    @Operation(summary = "Classify operational delay reason for an order (ops/restaurant/admin)")
    public SupportDtos.DelayClassificationResponse classifyDelay(
            @PathVariable("id") UUID orderId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        CurrentUser current = CurrentUser.from(jwt);
        if (current.role() != Role.ADMIN && current.role() != Role.RESTAURANT) {
            throw ApiException.forbidden("FORBIDDEN", "Only ADMIN or RESTAURANT can access ops delay diagnostics");
        }
        return supportService.classifyForOps(orderId, current);
    }
}
