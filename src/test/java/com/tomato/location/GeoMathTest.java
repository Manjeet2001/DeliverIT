package com.tomato.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class GeoMathTest {

    @Test
    void computesZeroDistanceForSamePoint() {
        double dist = GeoMath.haversineDistanceMeters(28.6139, 77.2090, 28.6139, 77.2090);
        assertThat(dist).isCloseTo(0.0, within(0.01));
    }

    @Test
    void computesReasonableCityDistanceAndEta() {
        // ~1.11 km per 0.01 deg latitude
        double dist = GeoMath.haversineDistanceMeters(28.6139, 77.2090, 28.6239, 77.2090);
        assertThat(dist).isBetween(1050.0, 1180.0);

        // ~1.11 km * 1.3 road factor = ~1.44 km at 25 km/h (~6.94 m/s) => ~208 seconds
        long etaSeconds = GeoMath.estimateEtaSeconds(dist, 25.0);
        assertThat(etaSeconds).isBetween(180L, 240L);
    }

    @Test
    void appliesMinimumSpeedFloorWhenRiderIsStopped() {
        long eta = GeoMath.estimateEtaSeconds(1000.0, 0.0);
        // 1000m * 1.3 = 1300m at 10 km/h (2.778 m/s) => ~468s
        assertThat(eta).isBetween(440L, 500L);
    }

    @Test
    void validatesRedisGeoCoordinateBounds() {
        assertThat(GeoMath.isValidRedisGeoCoordinate(28.6139, 77.2090)).isTrue();
        assertThat(GeoMath.isValidRedisGeoCoordinate(-85.05112878, -180.0)).isTrue();
        assertThat(GeoMath.isValidRedisGeoCoordinate(85.05112878, 180.0)).isTrue();

        assertThat(GeoMath.isValidRedisGeoCoordinate(-90.0, -180.0)).isFalse();
        assertThat(GeoMath.isValidRedisGeoCoordinate(90.0, 0.0)).isFalse();
        assertThat(GeoMath.isValidRedisGeoCoordinate(0.0, 181.0)).isFalse();
        assertThat(GeoMath.isValidRedisGeoCoordinate(Double.NaN, 77.2090)).isFalse();
    }
}
