package com.tomato.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.common.config.AppProperties;
import com.tomato.user.Role;
import com.tomato.user.UserEntity;
import java.lang.reflect.Field;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;

class JwtServiceTest {

    private static AppProperties propsWithSecret(String secret) {
        return new AppProperties(
                new AppProperties.Jwt(secret, "tomato-delivery", 3600),
                new AppProperties.Payment("whsec_test", 300),
                new AppProperties.Eval(true),
                new AppProperties.Dispatch(30, 5.0, 1000, 10, 5),
                new AppProperties.Location(60, 5000, 25.0),
                new AppProperties.Ai("", "https://api.groq.com/openai", "llama-3.3-70b-versatile"),
                new AppProperties.RateLimit(false, 300, 20),
                new AppProperties.Bonus(true, 800, 2000, true)
        );
    }

    @Test
    void issuesAndDecodesRiderTokenWithClaims() throws Exception {
        AppProperties props = propsWithSecret("0123456789abcdef0123456789abcdef");
        JwtConfig config = new JwtConfig();
        SecretKey key = config.jwtSecretKey(props);
        JwtEncoder encoder = config.jwtEncoder(key);
        JwtDecoder decoder = config.jwtDecoder(key);
        JwtService jwtService = new JwtService(encoder, props);

        UserEntity user = new UserEntity("rider@tomato.local", "hash", Role.RIDER);
        UUID userId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        Field idField = UserEntity.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(user, userId);

        String token = jwtService.issueToken(user, riderId, null);
        Jwt jwt = decoder.decode(token);
        CurrentUser current = CurrentUser.from(jwt);

        assertThat(current.userId()).isEqualTo(userId);
        assertThat(current.riderId()).isEqualTo(riderId);
        assertThat(current.restaurantId()).isNull();
        assertThat(current.role()).isEqualTo(Role.RIDER);
        assertThat(current.email()).isEqualTo("rider@tomato.local");
    }

    @Test
    void rejectsShortJwtSecret() {
        AppProperties props = propsWithSecret("too-short");
        JwtConfig config = new JwtConfig();

        assertThatThrownBy(() -> config.jwtSecretKey(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }
}
