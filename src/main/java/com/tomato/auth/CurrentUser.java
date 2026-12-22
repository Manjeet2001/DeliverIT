package com.tomato.auth;

import com.tomato.user.Role;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public record CurrentUser(
        UUID userId,
        String email,
        Role role,
        UUID riderId,
        UUID restaurantId
) {
    public static CurrentUser from(Jwt jwt) {
        String riderClaim = jwt.getClaimAsString("rider_id");
        String restaurantClaim = jwt.getClaimAsString("restaurant_id");
        return new CurrentUser(
                UUID.fromString(jwt.getSubject()),
                jwt.getClaimAsString("email"),
                Role.valueOf(jwt.getClaimAsString("role")),
                riderClaim == null ? null : UUID.fromString(riderClaim),
                restaurantClaim == null ? null : UUID.fromString(restaurantClaim)
        );
    }

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}
