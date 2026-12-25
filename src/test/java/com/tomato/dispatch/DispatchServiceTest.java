package com.tomato.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.auth.CurrentUser;
import com.tomato.bonus.BatchingService;
import com.tomato.bonus.SurgeService;
import com.tomato.common.config.AppProperties;
import com.tomato.common.error.ApiException;
import com.tomato.location.LocationDtos;
import com.tomato.location.RiderLocationService;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.user.RiderEntity;
import com.tomato.user.RiderRepository;
import com.tomato.user.Role;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class DispatchServiceTest {

    private DispatchJobRepository jobRepo;
    private DispatchOfferRepository offerRepo;
    private OrderRepository orderRepo;
    private RiderRepository riderRepo;
    private RiderLocationService locationService;
    private BatchingService batchingService;
    private SurgeService surgeService;
    private ApplicationEventPublisher eventPublisher;
    private DispatchService dispatchService;

    @BeforeEach
    void setUp() {
        jobRepo = mock(DispatchJobRepository.class);
        offerRepo = mock(DispatchOfferRepository.class);
        orderRepo = mock(OrderRepository.class);
        riderRepo = mock(RiderRepository.class);
        locationService = mock(RiderLocationService.class);
        batchingService = mock(BatchingService.class);
        surgeService = mock(SurgeService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);

        when(batchingService.findBatchCandidate(any(), any())).thenReturn(Optional.empty());
        when(surgeService.currentSurge()).thenReturn(new SurgeService.SurgeSnapshot(1.0, 0, 2, false, Instant.now()));
        when(surgeService.scoreCandidate(anyDouble(), anyInt(), anyDouble())).thenAnswer(inv -> inv.getArgument(0));

        AppProperties props = new AppProperties(
                new AppProperties.Jwt("0123456789abcdef0123456789abcdef", "tomato", 3600),
                new AppProperties.Payment("whsec_test", 300),
                new AppProperties.Eval(true),
                new AppProperties.Dispatch(30, 5.0, 1000, 10, 5),
                new AppProperties.Location(60, 5000, 25.0),
                new AppProperties.Ai("", "https://api.groq.com/openai", "llama-3.3-70b-versatile"),
                new AppProperties.RateLimit(false, 300, 20),
                new AppProperties.Bonus(true, 800, 2000, true)
        );

        dispatchService = new DispatchService(
                jobRepo, offerRepo, orderRepo, riderRepo, locationService,
                batchingService, surgeService, props, eventPublisher
        );
    }

    @Test
    void acceptsValidOfferAndUpdatesOfferRiderAndOrder() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();

        DispatchOfferEntity offer = new DispatchOfferEntity(orderId, riderId, 500.0, Instant.now().plusSeconds(25));
        setId(offer, offerId);

        RiderEntity rider = new RiderEntity(riderUserId, 2);
        setId(rider, riderId);

        OrderEntity order = new OrderEntity(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("250.00"),
                28.6139, 77.2090, 28.6239, 77.2190);
        setId(order, orderId);
        order.setStatus(OrderStatus.READY);

        when(offerRepo.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));
        when(riderRepo.findByIdForUpdate(riderId)).thenReturn(Optional.of(rider));
        when(orderRepo.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        CurrentUser caller = new CurrentUser(riderUserId, "r@tomato.local", Role.RIDER, riderId, null);
        DispatchDtos.AcceptOfferResponse response = dispatchService.acceptOffer(riderId, offerId, caller);

        assertThat(response.status()).isEqualTo("ACCEPTED");
        assertThat(response.orderId()).isEqualTo(orderId);
        assertThat(response.estimatedDeliveryAt()).isNotNull();
        assertThat(offer.getStatus()).isEqualTo(DispatchOfferStatus.ACCEPTED);
        assertThat(rider.getActiveOrderCount()).isEqualTo(1);
        assertThat(order.getAssignedRiderId()).isEqualTo(riderId);
        verify(eventPublisher).publishEvent(any(OrderAssignedEvent.class));
    }

    @Test
    void rejectsLateAcceptAfterTimeout() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        DispatchOfferEntity expiredOffer = new DispatchOfferEntity(
                UUID.randomUUID(), riderId, 300.0, Instant.now().minusSeconds(5));
        setId(expiredOffer, offerId);

        when(offerRepo.findByIdForUpdate(offerId)).thenReturn(Optional.of(expiredOffer));
        CurrentUser caller = new CurrentUser(UUID.randomUUID(), "r@tomato.local", Role.RIDER, riderId, null);

        assertThatThrownBy(() -> dispatchService.acceptOffer(riderId, offerId, caller))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void rejectsAcceptWhenRiderAtCapacity() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        DispatchOfferEntity offer = new DispatchOfferEntity(
                UUID.randomUUID(), riderId, 300.0, Instant.now().plusSeconds(20));
        setId(offer, offerId);

        RiderEntity fullRider = new RiderEntity(UUID.randomUUID(), 2);
        setId(fullRider, riderId);
        fullRider.setActiveOrderCount(2);

        when(offerRepo.findByIdForUpdate(offerId)).thenReturn(Optional.of(offer));
        when(riderRepo.findByIdForUpdate(riderId)).thenReturn(Optional.of(fullRider));
        CurrentUser caller = new CurrentUser(UUID.randomUUID(), "r@tomato.local", Role.RIDER, riderId, null);

        assertThatThrownBy(() -> dispatchService.acceptOffer(riderId, offerId, caller))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("capacity");
    }

    @Test
    void workerSkipsAlreadyOfferedRiderAndOffersNextNearestAvailable() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID alreadyOfferedRider = UUID.randomUUID();
        UUID nextRider = UUID.randomUUID();

        DispatchJobEntity job = new DispatchJobEntity(orderId);
        OrderEntity order = new OrderEntity(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100.00"),
                28.6139, 77.2090, 28.6239, 77.2190);
        setId(order, orderId);
        order.setStatus(OrderStatus.READY);

        when(jobRepo.lockNextPendingJobs(anyInt())).thenReturn(List.of(job));
        when(orderRepo.findById(orderId)).thenReturn(Optional.of(order));
        when(offerRepo.existsByOrderIdAndStatusIn(any(), any())).thenReturn(false);
        when(locationService.findNearestOnlineRiders(anyDouble(), anyDouble(), anyDouble(), anyInt()))
                .thenReturn(List.of(
                        new LocationDtos.NearbyRider(alreadyOfferedRider, 28.6140, 77.2091, 100.0),
                        new LocationDtos.NearbyRider(nextRider, 28.6150, 77.2095, 250.0)
                ));
        RiderEntity nextRiderEntity = new RiderEntity(UUID.randomUUID(), 2);
        setId(nextRiderEntity, nextRider);
        when(offerRepo.findOfferedRiderIdsForOrder(orderId)).thenReturn(Set.of(alreadyOfferedRider));
        when(riderRepo.findAllById(List.of(nextRider))).thenReturn(List.of(nextRiderEntity));

        int count = dispatchService.processPendingJobs(10);

        assertThat(count).isEqualTo(1);
        ArgumentCaptor<DispatchOfferEntity> captor = ArgumentCaptor.forClass(DispatchOfferEntity.class);
        verify(offerRepo).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getRiderId()).isEqualTo(nextRider);
        assertThat(captor.getValue().getOrderId()).isEqualTo(orderId);
        assertThat(job.getStatus()).isEqualTo(DispatchJobStatus.DONE);
    }

    @Test
    void workerMarksJobExhaustedWhenPickupCoordinatesAreOutsideRedisGeoBounds() throws Exception {
        UUID orderId = UUID.randomUUID();
        DispatchJobEntity job = new DispatchJobEntity(orderId);
        OrderEntity order = new OrderEntity(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100.00"),
                -90.0, -180.0, 28.6239, 77.2190);
        setId(order, orderId);
        order.setStatus(OrderStatus.READY);

        when(jobRepo.lockNextPendingJobs(anyInt())).thenReturn(List.of(job));
        when(orderRepo.findById(orderId)).thenReturn(Optional.of(order));
        when(offerRepo.existsByOrderIdAndStatusIn(any(), any())).thenReturn(false);

        int count = dispatchService.processPendingJobs(10);

        assertThat(count).isEqualTo(1);
        assertThat(job.getStatus()).isEqualTo(DispatchJobStatus.EXHAUSTED);
        assertThat(job.getAttemptCount()).isEqualTo(1);
        verify(locationService, never()).findNearestOnlineRiders(anyDouble(), anyDouble(), anyDouble(), anyInt());
        verify(jobRepo).save(job);
    }

    private static void setId(Object entity, UUID id) throws Exception {
        Field field = entity.getClass().getDeclaredField("id");
        field.setAccessible(true);
        field.set(entity, id);
    }
}
