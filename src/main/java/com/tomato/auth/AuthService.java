package com.tomato.auth;

import com.tomato.common.error.ApiException;
import com.tomato.user.RestaurantEntity;
import com.tomato.user.RestaurantRepository;
import com.tomato.user.RiderEntity;
import com.tomato.user.RiderRepository;
import com.tomato.user.Role;
import com.tomato.user.UserEntity;
import com.tomato.user.UserRepository;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(
            UserRepository userRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService
    ) {
        this.userRepository = userRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest request) {
        if (request.role() == Role.ADMIN) {
            throw ApiException.forbidden("ADMIN_SELF_REGISTER_FORBIDDEN", "Cannot self-register as ADMIN");
        }
        if (request.role() == Role.RESTAURANT && (request.lat() == null || request.lng() == null)) {
            throw ApiException.badRequest("RESTAURANT_LOCATION_REQUIRED",
                    "lat and lng are required when registering a RESTAURANT");
        }

        String normalizedEmail = request.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw ApiException.conflict("EMAIL_ALREADY_EXISTS", "An account with this email already exists");
        }

        UserEntity user = userRepository.save(new UserEntity(
                normalizedEmail,
                passwordEncoder.encode(request.password()),
                request.role()
        ));

        UUID riderId = null;
        UUID restaurantId = null;

        if (request.role() == Role.RIDER) {
            int capacity = request.riderCapacity() != null ? request.riderCapacity() : 2;
            RiderEntity rider = riderRepository.save(new RiderEntity(user.getId(), capacity));
            riderId = rider.getId();
        } else if (request.role() == Role.RESTAURANT) {
            String name = StringUtils.hasText(request.restaurantName())
                    ? request.restaurantName().trim()
                    : "Restaurant-" + user.getId().toString().substring(0, 8);
            RestaurantEntity restaurant = restaurantRepository.save(
                    new RestaurantEntity(user.getId(), name, request.lat(), request.lng())
            );
            restaurantId = restaurant.getId();
        }

        String token = jwtService.issueToken(user, riderId, restaurantId);
        return new AuthDtos.AuthResponse(user.getId(), user.getEmail(), user.getRole(), token, riderId, restaurantId);
    }

    @Transactional(readOnly = true)
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase();
        UserEntity user = userRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid email or password"));

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid email or password");
        }

        UUID riderId = null;
        UUID restaurantId = null;

        if (user.getRole() == Role.RIDER) {
            riderId = riderRepository.findByUserId(user.getId()).map(RiderEntity::getId).orElse(null);
        } else if (user.getRole() == Role.RESTAURANT) {
            restaurantId = restaurantRepository.findFirstByOwnerUserId(user.getId())
                    .map(RestaurantEntity::getId)
                    .orElse(null);
        }

        String token = jwtService.issueToken(user, riderId, restaurantId);
        return new AuthDtos.AuthResponse(user.getId(), user.getEmail(), user.getRole(), token, riderId, restaurantId);
    }
}
