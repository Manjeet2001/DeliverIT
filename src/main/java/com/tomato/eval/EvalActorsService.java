package com.tomato.eval;

import com.tomato.auth.JwtService;
import com.tomato.location.GeoMath;
import com.tomato.user.RestaurantEntity;
import com.tomato.user.RestaurantRepository;
import com.tomato.user.RiderEntity;
import com.tomato.user.RiderRepository;
import com.tomato.user.Role;
import com.tomato.user.UserEntity;
import com.tomato.user.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EvalActorsService {

    private final UserRepository userRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public EvalActorsService(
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
    public EvalDtos.CreateActorsResponse createActors(EvalDtos.CreateActorsRequest request) {
        String batchId = UUID.randomUUID().toString().substring(0, 8);
        // Hash once per batch so seeding 100+ eval actors stays fast on free-tier CPUs
        String sharedPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
        int capacity = request.resolvedRiderCapacity();
        double baseLat = request.near().lat();
        double baseLng = request.near().lng();

        List<EvalDtos.RiderActor> riders = new ArrayList<>(request.riderCount());
        for (int i = 0; i < request.riderCount(); i++) {
            String email = "eval-rider-" + batchId + "-" + i + "@tomato.local";
            UserEntity user = userRepository.save(new UserEntity(email, sharedPasswordHash, Role.RIDER));
            RiderEntity rider = riderRepository.save(new RiderEntity(user.getId(), capacity));
            String token = jwtService.issueToken(user, rider.getId(), null);
            riders.add(new EvalDtos.RiderActor(rider.getId(), token, rider.getCapacity()));
        }

        List<EvalDtos.RestaurantActor> restaurants = new ArrayList<>(request.restaurantCount());
        for (int i = 0; i < request.restaurantCount(); i++) {
            String email = "eval-restaurant-" + batchId + "-" + i + "@tomato.local";
            UserEntity user = userRepository.save(new UserEntity(email, sharedPasswordHash, Role.RESTAURANT));
            double latOffset = ((i % 5) - 2) * 0.0004;
            double lngOffset = (((i / 5) % 5) - 2) * 0.0004;
            double lat = clamp(baseLat + latOffset, GeoMath.REDIS_GEO_MIN_LAT, GeoMath.REDIS_GEO_MAX_LAT);
            double lng = clamp(baseLng + lngOffset, GeoMath.MIN_LNG, GeoMath.MAX_LNG);
            RestaurantEntity restaurant = restaurantRepository.save(
                    new RestaurantEntity(user.getId(), "Eval Restaurant " + batchId + "-" + i, lat, lng)
            );
            String token = jwtService.issueToken(user, null, restaurant.getId());
            restaurants.add(new EvalDtos.RestaurantActor(restaurant.getId(), token));
        }

        List<EvalDtos.CustomerActor> customers = new ArrayList<>(request.customerCount());
        for (int i = 0; i < request.customerCount(); i++) {
            String email = "eval-customer-" + batchId + "-" + i + "@tomato.local";
            UserEntity user = userRepository.save(new UserEntity(email, sharedPasswordHash, Role.CUSTOMER));
            String token = jwtService.issueToken(user, null, null);
            customers.add(new EvalDtos.CustomerActor(user.getId(), token));
        }

        return new EvalDtos.CreateActorsResponse(riders, restaurants, customers);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
