package com.tomato.location;

/**
 * Pure geographic math utilities for straight-line distance and urban ETA estimation.
 */
public final class GeoMath {

    public static final double REDIS_GEO_MIN_LAT = -85.05112878;
    public static final double REDIS_GEO_MAX_LAT = 85.05112878;
    public static final double MIN_LNG = -180.0;
    public static final double MAX_LNG = 180.0;

    private static final double EARTH_RADIUS_METERS = 6_371_000.0;
    private static final double URBAN_ROAD_FACTOR = 1.3;
    private static final double MIN_EFFECTIVE_SPEED_KMH = 10.0;

    private GeoMath() {}

    /**
     * Redis GEO uses Web Mercator (EPSG:3857), which restricts latitude to [-85.05112878, 85.05112878].
     */
    public static boolean isValidRedisGeoCoordinate(double lat, double lng) {
        return Double.isFinite(lat) && Double.isFinite(lng)
                && lat >= REDIS_GEO_MIN_LAT && lat <= REDIS_GEO_MAX_LAT
                && lng >= MIN_LNG && lng <= MAX_LNG;
    }

    public static double haversineDistanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double radLat1 = Math.toRadians(lat1);
        double radLat2 = Math.toRadians(lat2);

        double sinLat = Math.sin(dLat / 2.0);
        double sinLng = Math.sin(dLng / 2.0);
        double a = sinLat * sinLat + Math.cos(radLat1) * Math.cos(radLat2) * sinLng * sinLng;
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
        return EARTH_RADIUS_METERS * c;
    }

    /**
     * Estimates travel time in seconds applying an urban road factor over Haversine distance.
     */
    public static long estimateEtaSeconds(double distanceMeters, double speedKmh) {
        if (distanceMeters <= 0.0) {
            return 0L;
        }
        double effectiveSpeedKmh = Math.max(speedKmh, MIN_EFFECTIVE_SPEED_KMH);
        double speedMps = effectiveSpeedKmh * 1000.0 / 3600.0;
        double roadDistanceMeters = distanceMeters * URBAN_ROAD_FACTOR;
        return Math.max(15L, Math.round(roadDistanceMeters / speedMps));
    }
}
