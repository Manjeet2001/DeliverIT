package com.tomato.location;

import com.tomato.auth.CurrentUser;
import com.tomato.common.config.AppProperties;
import com.tomato.common.error.ApiException;
import com.tomato.user.Role;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;

/**
 * High-throughput rider location store backed exclusively by Redis (zero Postgres write per 5s ping).
 *
 * Keys:
 *   riders:geo          (GEO)  -> coordinates of online riders (lon, lat)
 *   riders:last_seen    (ZSET) -> riderId -> epoch millis of last ping
 *   rider:state:{id}    (HASH) -> latest lat, lng, speed_kmh, heading, updated_at (TTL >= 120s)
 */
@Service
public class RiderLocationService {

    private static final Logger log = LoggerFactory.getLogger(RiderLocationService.class);

    public static final String GEO_KEY = "riders:geo";
    public static final String LAST_SEEN_KEY = "riders:last_seen";
    private static final String STATE_KEY_PREFIX = "rider:state:";

    private final StringRedisTemplate redisTemplate;
    private final AppProperties appProperties;
    private final ApplicationEventPublisher eventPublisher;

    public RiderLocationService(
            StringRedisTemplate redisTemplate,
            AppProperties appProperties,
            ApplicationEventPublisher eventPublisher
    ) {
        this.redisTemplate = redisTemplate;
        this.appProperties = appProperties;
        this.eventPublisher = eventPublisher;
    }

    public LocationDtos.LocationPingResponse recordPing(
            UUID riderId,
            LocationDtos.LocationPingRequest request,
            CurrentUser currentUser
    ) {
        assertCanUpdateLocation(riderId, currentUser);
        if (!GeoMath.isValidRedisGeoCoordinate(request.lat(), request.lng())) {
            throw ApiException.badRequest(
                    "INVALID_COORDINATES",
                    "Coordinates must be within Redis GEO bounds (lat -85.05112878..85.05112878, lng -180..180)"
            );
        }

        Instant now = Instant.now();
        long nowMillis = now.toEpochMilli();
        String member = riderId.toString();
        String stateKey = STATE_KEY_PREFIX + member;
        long stateTtlSeconds = Math.max(120L, appProperties.location().offlineAfterSeconds() * 2L);

        byte[] geoKeyBytes = GEO_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] lastSeenKeyBytes = LAST_SEEN_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] stateKeyBytes = stateKey.getBytes(StandardCharsets.UTF_8);
        byte[] memberBytes = member.getBytes(StandardCharsets.UTF_8);

        Map<byte[], byte[]> hash = new HashMap<>();
        hash.put(bytes("lat"), bytes(Double.toString(request.lat())));
        hash.put(bytes("lng"), bytes(Double.toString(request.lng())));
        hash.put(bytes("updated_at"), bytes(now.toString()));
        if (request.speedKmh() != null) {
            hash.put(bytes("speed_kmh"), bytes(Double.toString(request.speedKmh())));
        }
        if (request.heading() != null) {
            hash.put(bytes("heading"), bytes(Double.toString(request.heading())));
        }

        // Single Redis pipeline round-trip: GEOADD (lng, lat) + ZADD last_seen + HSET state + EXPIRE
        redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            connection.geoCommands().geoAdd(geoKeyBytes, new Point(request.lng(), request.lat()), memberBytes);
            connection.zSetCommands().zAdd(lastSeenKeyBytes, nowMillis, memberBytes);
            connection.hashCommands().hMSet(stateKeyBytes, hash);
            connection.keyCommands().expire(stateKeyBytes, stateTtlSeconds);
            return null;
        });

        eventPublisher.publishEvent(new RiderLocationUpdatedEvent(
                riderId, request.lat(), request.lng(), request.speedKmh(), request.heading(), now
        ));

        return new LocationDtos.LocationPingResponse(riderId, request.lat(), request.lng(), "ONLINE", now);
    }

    public Optional<LocationDtos.RiderLocationState> getLocationIfOnline(UUID riderId) {
        String member = riderId.toString();
        Double lastSeenMillis = redisTemplate.opsForZSet().score(LAST_SEEN_KEY, member);
        if (lastSeenMillis == null || isStale(lastSeenMillis.longValue(), Instant.now())) {
            return Optional.empty();
        }

        Map<Object, Object> entries = redisTemplate.opsForHash().entries(STATE_KEY_PREFIX + member);
        if (entries.isEmpty() || !entries.containsKey("lat") || !entries.containsKey("lng")) {
            return Optional.empty();
        }

        return Optional.of(new LocationDtos.RiderLocationState(
                riderId,
                Double.parseDouble(entries.get("lat").toString()),
                Double.parseDouble(entries.get("lng").toString()),
                parseOptionalDouble(entries.get("speed_kmh")),
                parseOptionalDouble(entries.get("heading")),
                entries.containsKey("updated_at") ? Instant.parse(entries.get("updated_at").toString()) : null
        ));
    }

    /**
     * Queries Redis GEO for nearest riders within radiusKm, filtering out any rider whose
     * last_seen heartbeat is older than offlineAfterSeconds (even before the sweeper runs).
     */
    public List<LocationDtos.NearbyRider> findNearestOnlineRiders(
            double lat,
            double lng,
            double radiusKm,
            int limit
    ) {
        if (!GeoMath.isValidRedisGeoCoordinate(lat, lng)) {
            log.warn("Skipping Redis GEOSEARCH for out-of-range coordinates (lat={}, lng={})", lat, lng);
            return List.of();
        }
        GeoReference<String> reference = GeoReference.fromCoordinate(lng, lat);
        Distance radius = new Distance(radiusKm, Metrics.KILOMETERS);
        RedisGeoCommands.GeoSearchCommandArgs args = RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                .includeDistance()
                .includeCoordinates()
                .sortAscending()
                .limit(limit);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                redisTemplate.opsForGeo().search(GEO_KEY, reference, radius, args);

        if (results == null || results.getContent().isEmpty()) {
            return List.of();
        }

        Instant now = Instant.now();
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> content = results.getContent();
        byte[] lastSeenKeyBytes = LAST_SEEN_KEY.getBytes(StandardCharsets.UTF_8);
        byte[][] memberBytes = content.stream()
                .map(r -> bytes(r.getContent().getName()))
                .toArray(byte[][]::new);
        List<Double> scores = redisTemplate.execute((RedisCallback<List<Double>>) connection ->
                connection.zSetCommands().zMScore(lastSeenKeyBytes, memberBytes));

        List<LocationDtos.NearbyRider> freshRiders = new ArrayList<>();
        List<String> staleMembers = new ArrayList<>();

        for (int i = 0; i < content.size(); i++) {
            GeoResult<RedisGeoCommands.GeoLocation<String>> result = content.get(i);
            RedisGeoCommands.GeoLocation<String> geoLoc = result.getContent();
            String member = geoLoc.getName();
            Double lastSeenMillis = (scores != null && i < scores.size()) ? scores.get(i) : null;
            if (lastSeenMillis == null || isStale(lastSeenMillis.longValue(), now)) {
                staleMembers.add(member);
                continue;
            }
            Point point = geoLoc.getPoint();
            double distanceMeters = result.getDistance() != null
                    ? result.getDistance().in(Metrics.KILOMETERS).getValue() * 1000.0
                    : GeoMath.haversineDistanceMeters(lat, lng, point.getY(), point.getX());
            freshRiders.add(new LocationDtos.NearbyRider(
                    UUID.fromString(member),
                    point.getY(), // latitude
                    point.getX(), // longitude
                    distanceMeters
            ));
        }

        if (!staleMembers.isEmpty()) {
            removeRiders(staleMembers);
        }

        return freshRiders;
    }

    /**
     * Counts riders whose last_seen heartbeat is within offlineAfterSeconds (used by surge pricing).
     */
    public long countOnlineRiders() {
        long cutoffMillis = Instant.now()
                .minusSeconds(appProperties.location().offlineAfterSeconds())
                .toEpochMilli();
        Long count = redisTemplate.opsForZSet().count(LAST_SEEN_KEY, cutoffMillis, Double.POSITIVE_INFINITY);
        return count == null ? 0L : count;
    }

    /**
     * Removes all riders silent longer than offlineAfterSeconds from both GEO and last_seen sets.
     */
    public int evictOfflineRiders() {
        long cutoffMillis = Instant.now()
                .minusSeconds(appProperties.location().offlineAfterSeconds())
                .toEpochMilli();
        Set<String> stale = redisTemplate.opsForZSet().rangeByScore(LAST_SEEN_KEY, Double.NEGATIVE_INFINITY, cutoffMillis);
        if (stale == null || stale.isEmpty()) {
            return 0;
        }
        removeRiders(new ArrayList<>(stale));
        log.debug("Evicted {} silent rider(s) from Redis GEO index", stale.size());
        return stale.size();
    }

    private void removeRiders(List<String> members) {
        String[] memberArray = members.toArray(new String[0]);
        redisTemplate.opsForGeo().remove(GEO_KEY, memberArray);
        redisTemplate.opsForZSet().remove(LAST_SEEN_KEY, (Object[]) memberArray);
    }

    private boolean isStale(long lastSeenMillis, Instant now) {
        long cutoffMillis = now.minusSeconds(appProperties.location().offlineAfterSeconds()).toEpochMilli();
        return lastSeenMillis <= cutoffMillis;
    }

    private void assertCanUpdateLocation(UUID riderId, CurrentUser currentUser) {
        if (currentUser.isAdmin()) {
            return;
        }
        if (currentUser.role() != Role.RIDER || !riderId.equals(currentUser.riderId())) {
            throw ApiException.forbidden("FORBIDDEN", "Riders may only update their own location");
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static Double parseOptionalDouble(Object raw) {
        if (raw == null) return null;
        try {
            return Double.parseDouble(raw.toString());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
