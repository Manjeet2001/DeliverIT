package com.tomato.location;

import com.tomato.auth.CurrentUser;
import com.tomato.common.error.ApiException;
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
@RequestMapping("/api/riders")
@Tag(name = "Riders & Locations")
public class RiderLocationController {

    private final RiderLocationService locationService;

    public RiderLocationController(RiderLocationService locationService) {
        this.locationService = locationService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Ingest a rider location ping into Redis GEO (5s cadence)")
    public LocationDtos.LocationPingResponse updateLocation(
            @PathVariable("id") UUID riderId,
            @Valid @RequestBody LocationDtos.LocationPingRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return locationService.recordPing(riderId, request, CurrentUser.from(jwt));
    }

    @GetMapping("/{id}/location")
    @Operation(summary = "Fetch a rider's latest location if currently online (last seen < 60s)")
    public LocationDtos.RiderLocationState getLocation(
            @PathVariable("id") UUID riderId,
            @AuthenticationPrincipal Jwt jwt
    ) {
        CurrentUser current = CurrentUser.from(jwt);
        if (!current.isAdmin() && !riderId.equals(current.riderId())) {
            throw ApiException.forbidden("FORBIDDEN", "Not allowed to view this rider's location");
        }
        return locationService.getLocationIfOnline(riderId)
                .orElseThrow(() -> ApiException.notFound("RIDER_OFFLINE", "Rider is offline or has no recent location"));
    }
}
