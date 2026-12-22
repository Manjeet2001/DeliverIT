package com.tomato.user;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiderRepository extends JpaRepository<RiderEntity, UUID> {
    Optional<RiderEntity> findByUserId(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RiderEntity r WHERE r.id = :id")
    Optional<RiderEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT r.id FROM RiderEntity r WHERE r.id IN :ids AND r.activeOrderCount < r.capacity")
    List<UUID> findAvailableRiderIds(@Param("ids") Collection<UUID> ids);

    List<RiderEntity> findByActiveOrderCountGreaterThanEqual(int count);

    @Modifying
    @Query("UPDATE RiderEntity r SET r.activeOrderCount = r.activeOrderCount - 1 WHERE r.id = :riderId AND r.activeOrderCount > 0")
    int decrementActiveOrderCount(@Param("riderId") UUID riderId);
}
