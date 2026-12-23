package com.tomato.location;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RiderOfflineSweeper {

    private static final Logger log = LoggerFactory.getLogger(RiderOfflineSweeper.class);

    private final RiderLocationService locationService;

    public RiderOfflineSweeper(RiderLocationService locationService) {
        this.locationService = locationService;
    }

    @Scheduled(fixedDelayString = "${app.location.sweeper-interval-ms:5000}")
    public void sweepOfflineRiders() {
        try {
            locationService.evictOfflineRiders();
        } catch (Exception ex) {
            log.warn("Failed to sweep offline riders from Redis: {}", ex.getMessage());
        }
    }
}
