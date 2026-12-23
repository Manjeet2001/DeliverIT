package com.tomato.dispatch;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DispatchOfferRepository extends JpaRepository<DispatchOfferEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM DispatchOfferEntity o WHERE o.id = :id")
    Optional<DispatchOfferEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT o FROM DispatchOfferEntity o "
            + "WHERE o.riderId = :riderId "
            + "AND o.status = com.tomato.dispatch.DispatchOfferStatus.PENDING "
            + "AND o.expiresAt > :now "
            + "ORDER BY o.createdAt ASC")
    List<DispatchOfferEntity> findActivePendingOffersForRider(
            @Param("riderId") UUID riderId,
            @Param("now") Instant now
    );

    @Query("SELECT o.riderId FROM DispatchOfferEntity o WHERE o.orderId = :orderId")
    Set<UUID> findOfferedRiderIdsForOrder(@Param("orderId") UUID orderId);

    boolean existsByOrderIdAndStatusIn(UUID orderId, List<DispatchOfferStatus> statuses);

    long countByOrderIdAndStatus(UUID orderId, DispatchOfferStatus status);

    @Query(value = "SELECT * FROM dispatch_offers "
            + "WHERE status = 'PENDING' AND expires_at <= now() "
            + "ORDER BY expires_at ASC "
            + "LIMIT :limit "
            + "FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<DispatchOfferEntity> lockExpiredPendingOffers(@Param("limit") int limit);
}
