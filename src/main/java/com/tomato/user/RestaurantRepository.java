package com.tomato.user;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RestaurantRepository extends JpaRepository<RestaurantEntity, UUID> {
    Optional<RestaurantEntity> findFirstByOwnerUserId(UUID ownerUserId);
}
