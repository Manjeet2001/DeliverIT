package com.tomato.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomato.auth.JwtService;
import com.tomato.user.RestaurantEntity;
import com.tomato.user.RestaurantRepository;
import com.tomato.user.RiderEntity;
import com.tomato.user.RiderRepository;
import com.tomato.user.UserEntity;
import com.tomato.user.UserRepository;
import java.lang.reflect.Field;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class EvalActorsServiceTest {

    @Test
    void createsRequestedCountsWithTokensAndCapacity() {
        UserRepository userRepo = mock(UserRepository.class);
        RestaurantRepository restaurantRepo = mock(RestaurantRepository.class);
        RiderRepository riderRepo = mock(RiderRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);

        when(encoder.encode(any())).thenReturn("hashed");
        when(userRepo.save(any(UserEntity.class))).thenAnswer(inv -> assignId(inv.getArgument(0), "id"));
        when(riderRepo.save(any(RiderEntity.class))).thenAnswer(inv -> assignId(inv.getArgument(0), "id"));
        when(restaurantRepo.save(any(RestaurantEntity.class))).thenAnswer(inv -> assignId(inv.getArgument(0), "id"));
        when(jwtService.issueToken(any(UserEntity.class), notNull(), isNull())).thenReturn("tok-rider");
        when(jwtService.issueToken(any(UserEntity.class), isNull(), notNull())).thenReturn("tok-rest");
        when(jwtService.issueToken(any(UserEntity.class), isNull(), isNull())).thenReturn("tok-cust");

        EvalActorsService service = new EvalActorsService(userRepo, restaurantRepo, riderRepo, encoder, jwtService);
        EvalDtos.CreateActorsResponse response = service.createActors(
                new EvalDtos.CreateActorsRequest(2, 1, 3, new EvalDtos.Near(28.6139, 77.2090), 3)
        );

        assertThat(response.riders()).hasSize(2);
        assertThat(response.riders()).allSatisfy(r -> {
            assertThat(r.id()).isNotNull();
            assertThat(r.token()).isNotBlank();
            assertThat(r.capacity()).isEqualTo(3);
        });
        assertThat(response.restaurants()).hasSize(1);
        assertThat(response.restaurants().getFirst().token()).isEqualTo("tok-rest");
        assertThat(response.customers()).hasSize(3);
    }

    private static <T> T assignId(T entity, String fieldName) throws Exception {
        Field field = entity.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(entity, UUID.randomUUID());
        return entity;
    }
}
