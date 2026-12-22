package com.tomato.order;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<OrderEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrderEntity o WHERE o.id = :id")
    Optional<OrderEntity> findByIdForUpdate(@Param("id") UUID id);

    List<OrderEntity> findByAssignedRiderIdAndStatusIn(UUID assignedRiderId, Collection<OrderStatus> statuses);

    long countByStatusAndAssignedRiderIdIsNull(OrderStatus status);

    List<OrderEntity> findByStatusAndAssignedRiderIdIsNotNull(OrderStatus status);
}
