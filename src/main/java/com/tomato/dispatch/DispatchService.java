package com.tomato.dispatch;

import com.tomato.auth.CurrentUser;
import com.tomato.bonus.BatchingService;
import com.tomato.bonus.SurgeService;
import com.tomato.common.config.AppProperties;
import com.tomato.common.error.ApiException;
import com.tomato.location.GeoMath;
import com.tomato.location.LocationDtos;
import com.tomato.location.RiderLocationService;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.user.RiderEntity;
import com.tomato.user.RiderRepository;
import com.tomato.user.Role;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final int GEO_CANDIDATE_LIMIT = 50;
    private static final List<DispatchOfferStatus> ACTIVE_OFFER_STATUSES =
            List.of(DispatchOfferStatus.PENDING, DispatchOfferStatus.ACCEPTED);

    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchOfferRepository dispatchOfferRepository;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationService locationService;
    private final BatchingService batchingService;
    private final SurgeService surgeService;
    private final AppProperties appProperties;
    private final ApplicationEventPublisher eventPublisher;

    public DispatchService(
            DispatchJobRepository dispatchJobRepository,
            DispatchOfferRepository dispatchOfferRepository,
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            RiderLocationService locationService,
            BatchingService batchingService,
            SurgeService surgeService,
            AppProperties appProperties,
            ApplicationEventPublisher eventPublisher
    ) {
        this.dispatchJobRepository = dispatchJobRepository;
        this.dispatchOfferRepository = dispatchOfferRepository;
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.locationService = locationService;
        this.batchingService = batchingService;
        this.surgeService = surgeService;
        this.appProperties = appProperties;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Claims up to batchSize pending dispatch jobs via FOR UPDATE SKIP LOCKED and attempts
     * to offer each order to the nearest available online rider not already offered that order.
     */
    @Transactional
    public int processPendingJobs(int batchSize) {
        List<DispatchJobEntity> jobs = dispatchJobRepository.lockNextPendingJobs(batchSize);
        if (jobs.isEmpty()) {
            return 0;
        }

        Instant now = Instant.now();
        int processed = 0;

        for (DispatchJobEntity job : jobs) {
            processed++;
            try {
                processSingleJob(job, now);
            } catch (DataIntegrityViolationException ex) {
                // Partial unique index prevented duplicate pending/accepted offer under parallel dispatch
                log.debug("Offer uniqueness prevented duplicate dispatch for order {}", job.getOrderId());
                job.setStatus(DispatchJobStatus.DONE);
                dispatchJobRepository.save(job);
            }
        }
        return processed;
    }

    private void processSingleJob(DispatchJobEntity job, Instant now) {
        Optional<OrderEntity> orderOpt = orderRepository.findById(job.getOrderId());
        if (orderOpt.isEmpty()) {
            job.setStatus(DispatchJobStatus.CANCELLED);
            dispatchJobRepository.save(job);
            return;
        }

        OrderEntity order = orderOpt.get();
        if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            job.setStatus(order.getStatus() == OrderStatus.CANCELLED
                    ? DispatchJobStatus.CANCELLED
                    : DispatchJobStatus.DONE);
            dispatchJobRepository.save(job);
            return;
        }

        if (dispatchOfferRepository.existsByOrderIdAndStatusIn(order.getId(), ACTIVE_OFFER_STATUSES)) {
            job.setStatus(DispatchJobStatus.DONE);
            dispatchJobRepository.save(job);
            return;
        }

        if (!GeoMath.isValidRedisGeoCoordinate(order.getPickupLat(), order.getPickupLng())) {
            job.setAttemptCount(job.getAttemptCount() + 1);
            job.setStatus(DispatchJobStatus.EXHAUSTED);
            dispatchJobRepository.save(job);
            log.warn("Dispatch marked EXHAUSTED for order {}: pickup coordinates ({}, {}) are outside Redis GEO bounds",
                    order.getId(), order.getPickupLat(), order.getPickupLng());
            return;
        }

        Optional<LocationDtos.NearbyRider> selected = selectBestCandidate(order);
        if (selected.isEmpty()) {
            int nextAttempt = job.getAttemptCount() + 1;
            job.setAttemptCount(nextAttempt);
            if (nextAttempt >= appProperties.dispatch().maxAttempts()) {
                job.setStatus(DispatchJobStatus.EXHAUSTED);
                log.warn("Dispatch exhausted for order {} after {} attempts", order.getId(), nextAttempt);
            } else {
                job.setStatus(DispatchJobStatus.PENDING);
                job.setNextRunAt(now.plusSeconds(appProperties.dispatch().retryBackoffSeconds()));
            }
            dispatchJobRepository.save(job);
            return;
        }

        LocationDtos.NearbyRider candidate = selected.get();
        Instant expiresAt = now.plusSeconds(appProperties.dispatch().offerTimeoutSeconds());
        DispatchOfferEntity offer = new DispatchOfferEntity(
                order.getId(), candidate.riderId(), candidate.distanceMeters(), expiresAt
        );
        dispatchOfferRepository.saveAndFlush(offer);

        job.setAttemptCount(job.getAttemptCount() + 1);
        job.setStatus(DispatchJobStatus.DONE);
        dispatchJobRepository.save(job);
        log.debug("Offered order {} to rider {} ({}m away, expires {})",
                order.getId(), candidate.riderId(), Math.round(candidate.distanceMeters()), expiresAt);
    }

    private Optional<LocationDtos.NearbyRider> selectBestCandidate(OrderEntity order) {
        Set<UUID> alreadyOffered = dispatchOfferRepository.findOfferedRiderIdsForOrder(order.getId());

        // Bonus: try 2-order route batching first when pickup and drop-off align cleanly
        Optional<LocationDtos.NearbyRider> batchCandidate = batchingService.findBatchCandidate(order, alreadyOffered);
        if (batchCandidate.isPresent()) {
            return batchCandidate;
        }

        List<LocationDtos.NearbyRider> nearbyRiders = locationService.findNearestOnlineRiders(
                order.getPickupLat(),
                order.getPickupLng(),
                appProperties.dispatch().radiusKm(),
                GEO_CANDIDATE_LIMIT
        );
        if (nearbyRiders.isEmpty()) {
            return Optional.empty();
        }

        List<UUID> unofferedIds = nearbyRiders.stream()
                .map(LocationDtos.NearbyRider::riderId)
                .filter(id -> !alreadyOffered.contains(id))
                .toList();

        if (unofferedIds.isEmpty()) {
            return Optional.empty();
        }

        Map<UUID, Integer> activeCounts = new HashMap<>();
        for (RiderEntity rider : riderRepository.findAllById(unofferedIds)) {
            if (rider.getActiveOrderCount() < rider.getCapacity()) {
                activeCounts.put(rider.getId(), rider.getActiveOrderCount());
            }
        }
        if (activeCounts.isEmpty()) {
            return Optional.empty();
        }

        // Bonus: surge-aware weighted score balances load across free riders during spikes
        double surgeMultiplier = surgeService.currentSurge().multiplier();
        return nearbyRiders.stream()
                .filter(r -> activeCounts.containsKey(r.riderId()))
                .min(Comparator.comparingDouble(r ->
                        surgeService.scoreCandidate(r.distanceMeters(), activeCounts.get(r.riderId()), surgeMultiplier)));
    }

    /**
     * Marks expired PENDING offers as EXPIRED and re-queues unassigned READY orders so
     * the dispatch worker immediately moves to the next nearest available rider.
     */
    @Transactional
    public int expireTimedOutOffers(int batchSize) {
        List<DispatchOfferEntity> expiredOffers = dispatchOfferRepository.lockExpiredPendingOffers(batchSize);
        if (expiredOffers.isEmpty()) {
            return 0;
        }

        Instant now = Instant.now();
        for (DispatchOfferEntity offer : expiredOffers) {
            offer.setStatus(DispatchOfferStatus.EXPIRED);
            offer.setRespondedAt(now);
            dispatchOfferRepository.save(offer);

            orderRepository.findById(offer.getOrderId()).ifPresent(order -> {
                if (order.getStatus() == OrderStatus.READY && order.getAssignedRiderId() == null) {
                    dispatchJobRepository.enqueueIfAbsent(order.getId());
                }
            });
        }

        log.debug("Expired {} timed-out dispatch offer(s)", expiredOffers.size());
        return expiredOffers.size();
    }

    @Transactional(readOnly = true)
    public DispatchDtos.RiderOffersResponse getActiveOffersForRider(UUID riderId, CurrentUser currentUser) {
        assertRiderAccess(riderId, currentUser);
        List<DispatchOfferEntity> offers =
                dispatchOfferRepository.findActivePendingOffersForRider(riderId, Instant.now());
        List<DispatchDtos.OfferSummary> summaries = offers.stream()
                .map(o -> new DispatchDtos.OfferSummary(o.getId(), o.getOrderId()))
                .toList();
        return new DispatchDtos.RiderOffersResponse(summaries);
    }

    /**
     * Atomic, deadlock-free offer acceptance with consistent lock ordering:
     *   1. dispatch_offers (FOR UPDATE)
     *   2. riders          (FOR UPDATE)
     *   3. orders          (FOR UPDATE)
     *
     * Guarantees zero double assignment, enforces rider capacity, and rejects late accepts after 30s timeout.
     */
    @Transactional
    public DispatchDtos.AcceptOfferResponse acceptOffer(UUID riderId, UUID offerId, CurrentUser currentUser) {
        assertRiderAccess(riderId, currentUser);
        Instant now = Instant.now();

        // 1. Lock offer row first
        DispatchOfferEntity offer = dispatchOfferRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> ApiException.notFound("OFFER_NOT_FOUND", "Dispatch offer not found"));

        if (!offer.getRiderId().equals(riderId)) {
            throw ApiException.forbidden("FORBIDDEN", "Offer does not belong to this rider");
        }
        if (offer.getStatus() == DispatchOfferStatus.EXPIRED) {
            throw ApiException.conflict("OFFER_EXPIRED", "Offer has expired");
        }
        if (offer.getStatus() != DispatchOfferStatus.PENDING) {
            throw ApiException.conflict("OFFER_NOT_PENDING", "Offer is no longer pending (status: " + offer.getStatus() + ")");
        }
        if (!offer.getExpiresAt().isAfter(now)) {
            throw ApiException.conflict("OFFER_EXPIRED", "Offer acceptance window has expired");
        }

        // 2. Lock rider row and check capacity
        RiderEntity rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> ApiException.notFound("RIDER_NOT_FOUND", "Rider not found"));

        if (rider.getActiveOrderCount() >= rider.getCapacity()) {
            throw ApiException.conflict("RIDER_AT_CAPACITY",
                    "Rider is already at maximum active order capacity (" + rider.getCapacity() + ")");
        }

        // 3. Lock order row and verify unassigned & READY
        OrderEntity order = orderRepository.findByIdForUpdate(offer.getOrderId())
                .orElseThrow(() -> ApiException.notFound("ORDER_NOT_FOUND", "Order not found"));

        if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            throw ApiException.conflict("ORDER_NOT_AVAILABLE", "Order is no longer available for assignment");
        }

        // 4. Atomically update all three rows
        offer.setStatus(DispatchOfferStatus.ACCEPTED);
        offer.setRespondedAt(now);
        dispatchOfferRepository.save(offer);

        rider.setActiveOrderCount(rider.getActiveOrderCount() + 1);
        riderRepository.save(rider);

        order.setAssignedRiderId(riderId);
        Instant eta = computeInitialEta(offer.getDistanceMeters(), order, now);
        order.setEstimatedDeliveryAt(eta);
        orderRepository.save(order);

        eventPublisher.publishEvent(new OrderAssignedEvent(order.getId(), riderId, eta, now));

        return new DispatchDtos.AcceptOfferResponse(offer.getId(), order.getId(), riderId, "ACCEPTED", eta);
    }

    private Instant computeInitialEta(Double riderToPickupMeters, OrderEntity order, Instant now) {
        double pickupDist = riderToPickupMeters != null ? riderToPickupMeters : 0.0;
        double deliveryDist = GeoMath.haversineDistanceMeters(
                order.getPickupLat(), order.getPickupLng(),
                order.getDeliveryLat(), order.getDeliveryLng()
        );
        double avgSpeed = appProperties.location().avgRiderSpeedKmh();
        long etaSeconds = GeoMath.estimateEtaSeconds(pickupDist + deliveryDist, avgSpeed);
        return now.plusSeconds(etaSeconds);
    }

    private void assertRiderAccess(UUID riderId, CurrentUser currentUser) {
        if (currentUser.isAdmin()) {
            return;
        }
        if (currentUser.role() != Role.RIDER || !riderId.equals(currentUser.riderId())) {
            throw ApiException.forbidden("FORBIDDEN", "Riders may only access their own offers");
        }
    }
}
