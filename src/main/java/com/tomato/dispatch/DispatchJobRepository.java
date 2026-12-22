package com.tomato.dispatch;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface DispatchJobRepository extends JpaRepository<DispatchJobEntity, UUID> {

    @Query(value = "SELECT * FROM dispatch_jobs "
            + "WHERE status = 'PENDING' AND next_run_at <= now() "
            + "ORDER BY created_at ASC "
            + "LIMIT :limit "
            + "FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<DispatchJobEntity> lockNextPendingJobs(@Param("limit") int limit);

    @Modifying
    @Transactional
    @Query(value = "INSERT INTO dispatch_jobs (order_id, status, attempt_count, next_run_at, created_at, updated_at) "
            + "VALUES (:orderId, 'PENDING', 0, now(), now(), now()) "
            + "ON CONFLICT (order_id) WHERE status IN ('PENDING', 'PROCESSING') DO NOTHING", nativeQuery = true)
    int enqueueIfAbsent(@Param("orderId") UUID orderId);

    @Modifying
    @Transactional
    @Query("UPDATE DispatchJobEntity j SET j.status = com.tomato.dispatch.DispatchJobStatus.CANCELLED, j.updatedAt = CURRENT_TIMESTAMP "
            + "WHERE j.orderId = :orderId AND j.status IN (com.tomato.dispatch.DispatchJobStatus.PENDING, com.tomato.dispatch.DispatchJobStatus.PROCESSING)")
    int cancelActiveJobsForOrder(@Param("orderId") UUID orderId);

    @Modifying
    @Transactional
    @Query(value = "UPDATE dispatch_offers SET status = 'CANCELLED', responded_at = now() "
            + "WHERE order_id = :orderId AND status = 'PENDING'", nativeQuery = true)
    int cancelPendingOffersForOrder(@Param("orderId") UUID orderId);
}
