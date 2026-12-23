package com.tomato.dispatch;

import com.tomato.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Dispatch & Offers")
public class RiderOffersController {

    private final DispatchService dispatchService;

    public RiderOffersController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List active, unexpired dispatch offers for a rider")
    public DispatchDtos.RiderOffersResponse getOffers(
            @PathVariable("id") UUID riderId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return dispatchService.getActiveOffersForRider(riderId, CurrentUser.from(jwt));
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Atomically accept a pending dispatch offer (enforces timeout, capacity, and single assignment)")
    public DispatchDtos.AcceptOfferResponse acceptOffer(
            @PathVariable("id") UUID riderId,
            @PathVariable("offerId") UUID offerId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return dispatchService.acceptOffer(riderId, offerId, CurrentUser.from(jwt));
    }
}
