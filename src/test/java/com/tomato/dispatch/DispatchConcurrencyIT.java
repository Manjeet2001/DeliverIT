package com.tomato.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.auth.CurrentUser;
import com.tomato.common.error.ApiException;
import com.tomato.eval.EvalActorsService;
import com.tomato.eval.EvalDtos;
import com.tomato.location.LocationDtos;
import com.tomato.location.RiderLocationService;
import com.tomato.order.OrderEntity;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.order.PaymentStatus;
import com.tomato.user.RiderEntity;
import com.tomato.user.RiderRepository;
import com.tomato.user.Role;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Integration tests verifying dispatch concurrency invariants against real PostgreSQL 16 + Redis 7.
 * Run with Docker available:
 *   mvn test -Dtest=DispatchConcurrencyIT
 */
@SpringBootTest
@Testcontainers
class DispatchConcurrencyIT {

    @Container
    @SuppressWarnings("resource") // Lifecycle managed by @Testcontainers extension
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("tomato")
            .withUsername("tomato")
            .withPassword("tomato");

    @Container
    @SuppressWarnings("resource") // Lifecycle managed by @Testcontainers extension
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.url", () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        registry.add("app.jwt.secret", () -> "0123456789abcdef0123456789abcdef-integration-test");
        registry.add("app.eval.enabled", () -> "true");
        registry.add("app.dispatch.worker-poll-interval-ms", () -> "600000");
        registry.add("app.location.sweeper-interval-ms", () -> "600000");
        registry.add("app.ratelimit.enabled", () -> "false");
    }

    @Autowired
    private EvalActorsService evalActorsService;

    @Autowired
    private RiderLocationService locationService;

    @Autowired
    private DispatchService dispatchService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private DispatchOfferRepository offerRepository;

    @Autowired
    private DispatchJobRepository jobRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void concurrentAcceptOnSameOfferAllowsExactlyOneWinner() throws Exception {
        EvalDtos.CreateActorsResponse actors = evalActorsService.createActors(
                new EvalDtos.CreateActorsRequest(1, 1, 1, new EvalDtos.Near(28.6139, 77.2090), 2));
        UUID riderId = actors.riders().getFirst().id();
        UUID restaurantId = actors.restaurants().getFirst().id();
        UUID customerId = actors.customers().getFirst().id();
        RiderEntity rider = riderRepository.findById(riderId).orElseThrow();
        CurrentUser riderUser = new CurrentUser(rider.getUserId(), "rider@test", Role.RIDER, riderId, null);

        OrderEntity order = createReadyOrder(customerId, restaurantId, 28.6139, 77.2090);
        DispatchOfferEntity offer = offerRepository.save(
                new DispatchOfferEntity(order.getId(), riderId, 150.0, Instant.now().plusSeconds(30)));

        int threads = 20;
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        runConcurrently(threads, () -> {
            try {
                dispatchService.acceptOffer(riderId, offer.getId(), riderUser);
                successes.incrementAndGet();
            } catch (ApiException ex) {
                conflicts.incrementAndGet();
            }
        });

        assertThat(successes.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(threads - 1);

        RiderEntity refreshedRider = riderRepository.findById(riderId).orElseThrow();
        OrderEntity refreshedOrder = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(refreshedRider.getActiveOrderCount()).isEqualTo(1);
        assertThat(refreshedOrder.getAssignedRiderId()).isEqualTo(riderId);
    }

    @Test
    void concurrentAcceptAcrossManyOffersNeverExceedsRiderCapacity() throws Exception {
        int capacity = 2;
        int offerCount = 8;
        EvalDtos.CreateActorsResponse actors = evalActorsService.createActors(
                new EvalDtos.CreateActorsRequest(1, 1, 1, new EvalDtos.Near(28.6139, 77.2090), capacity));
        UUID riderId = actors.riders().getFirst().id();
        UUID restaurantId = actors.restaurants().getFirst().id();
        UUID customerId = actors.customers().getFirst().id();
        RiderEntity rider = riderRepository.findById(riderId).orElseThrow();
        CurrentUser riderUser = new CurrentUser(rider.getUserId(), "rider@test", Role.RIDER, riderId, null);

        List<UUID> offerIds = new ArrayList<>();
        for (int i = 0; i < offerCount; i++) {
            OrderEntity order = createReadyOrder(customerId, restaurantId, 28.6139 + i * 0.0001, 77.2090);
            DispatchOfferEntity offer = offerRepository.save(
                    new DispatchOfferEntity(order.getId(), riderId, 100.0 + i, Instant.now().plusSeconds(30)));
            offerIds.add(offer.getId());
        }

        AtomicInteger successes = new AtomicInteger();
        AtomicInteger rejections = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(offerCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(offerCount)) {
            for (UUID offerId : offerIds) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        dispatchService.acceptOffer(riderId, offerId, riderUser);
                        successes.incrementAndGet();
                    } catch (ApiException ex) {
                        rejections.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        }

        assertThat(successes.get()).isEqualTo(capacity);
        assertThat(rejections.get()).isEqualTo(offerCount - capacity);
        assertThat(riderRepository.findById(riderId).orElseThrow().getActiveOrderCount()).isEqualTo(capacity);
    }

    @Test
    void expiredOfferIsRejectedAndReassignedToNextNearestRider() {
        EvalDtos.CreateActorsResponse actors = evalActorsService.createActors(
                new EvalDtos.CreateActorsRequest(2, 1, 1, new EvalDtos.Near(28.6139, 77.2090), 2));
        UUID rider1Id = actors.riders().get(0).id();
        UUID rider2Id = actors.riders().get(1).id();
        UUID restaurantId = actors.restaurants().getFirst().id();
        UUID customerId = actors.customers().getFirst().id();

        RiderEntity rider1 = riderRepository.findById(rider1Id).orElseThrow();
        RiderEntity rider2 = riderRepository.findById(rider2Id).orElseThrow();
        CurrentUser r1User = new CurrentUser(rider1.getUserId(), "r1@test", Role.RIDER, rider1Id, null);
        CurrentUser r2User = new CurrentUser(rider2.getUserId(), "r2@test", Role.RIDER, rider2Id, null);

        // Place rider 1 closer than rider 2
        locationService.recordPing(rider1Id, new LocationDtos.LocationPingRequest(28.6140, 77.2090, 20.0, 0.0), r1User);
        locationService.recordPing(rider2Id, new LocationDtos.LocationPingRequest(28.6160, 77.2090, 20.0, 0.0), r2User);

        OrderEntity order = createReadyOrder(customerId, restaurantId, 28.6139, 77.2090);
        jobRepository.enqueueIfAbsent(order.getId());
        dispatchService.processPendingJobs(10);

        List<DispatchDtos.OfferSummary> r1Offers = dispatchService.getActiveOffersForRider(rider1Id, r1User).offers();
        assertThat(r1Offers).hasSize(1);
        UUID firstOfferId = r1Offers.getFirst().offerId();

        // Backdate expiration past 30s window
        jdbcTemplate.update("UPDATE dispatch_offers SET expires_at = now() - interval '5 seconds' WHERE id = ?",
                firstOfferId);

        assertThatThrownBy(() -> dispatchService.acceptOffer(rider1Id, firstOfferId, r1User))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("expired");

        int expired = dispatchService.expireTimedOutOffers(10);
        assertThat(expired).isGreaterThanOrEqualTo(1);

        dispatchService.processPendingJobs(10);
        List<DispatchDtos.OfferSummary> r2Offers = dispatchService.getActiveOffersForRider(rider2Id, r2User).offers();
        assertThat(r2Offers).anyMatch(o -> o.orderId().equals(order.getId()));
    }

    @Test
    void parallelDispatchWorkersNeverCreateDuplicatePendingOffers() throws Exception {
        EvalDtos.CreateActorsResponse actors = evalActorsService.createActors(
                new EvalDtos.CreateActorsRequest(3, 1, 1, new EvalDtos.Near(28.6500, 77.2500), 2));
        UUID restaurantId = actors.restaurants().getFirst().id();
        UUID customerId = actors.customers().getFirst().id();

        for (EvalDtos.RiderActor actor : actors.riders()) {
            RiderEntity rider = riderRepository.findById(actor.id()).orElseThrow();
            CurrentUser rUser = new CurrentUser(rider.getUserId(), "r@test", Role.RIDER, actor.id(), null);
            locationService.recordPing(actor.id(),
                    new LocationDtos.LocationPingRequest(28.6501, 77.2501, 20.0, 0.0), rUser);
        }

        OrderEntity order = createReadyOrder(customerId, restaurantId, 28.6500, 77.2500);
        jobRepository.enqueueIfAbsent(order.getId());

        runConcurrently(8, () -> dispatchService.processPendingJobs(10));

        Integer pendingCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM dispatch_offers WHERE order_id = ? AND status = 'PENDING'",
                Integer.class, order.getId());
        assertThat(pendingCount).isEqualTo(1);
    }

    private OrderEntity createReadyOrder(UUID customerId, UUID restaurantId, double lat, double lng) {
        OrderEntity order = new OrderEntity(
                customerId, restaurantId, new BigDecimal("199.00"),
                lat, lng, lat + 0.005, lng + 0.005
        );
        order.setPaymentStatus(PaymentStatus.SUCCEEDED);
        order.setStatus(OrderStatus.READY);
        order.setReadyAt(Instant.now());
        return orderRepository.saveAndFlush(order);
    }

    private static void runConcurrently(int threadCount, Runnable task) throws Exception {
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(threadCount);
        try (ExecutorService pool = Executors.newFixedThreadPool(threadCount)) {
            for (int i = 0; i < threadCount; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    task.run();
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        }
    }
}
