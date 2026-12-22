package com.tomato.auth;

import com.tomato.common.config.AppProperties;
import com.tomato.user.UserEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private final JwtEncoder jwtEncoder;
    private final AppProperties appProperties;

    public JwtService(JwtEncoder jwtEncoder, AppProperties appProperties) {
        this.jwtEncoder = jwtEncoder;
        this.appProperties = appProperties;
    }

    public String issueToken(UserEntity user, UUID riderId, UUID restaurantId) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(appProperties.jwt().ttlSeconds());

        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(appProperties.jwt().issuer())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .claim("role", user.getRole().name());

        if (riderId != null) {
            claims.claim("rider_id", riderId.toString());
        }
        if (restaurantId != null) {
            claims.claim("restaurant_id", restaurantId.toString());
        }

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }
}
