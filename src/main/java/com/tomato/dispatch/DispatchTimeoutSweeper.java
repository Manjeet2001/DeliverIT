package com.tomato.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DispatchTimeoutSweeper {

    private static final Logger log = LoggerFactory.getLogger(DispatchTimeoutSweeper.class);
    private static final int BATCH_SIZE = 50;

    private final DispatchService dispatchService;

    public DispatchTimeoutSweeper(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @Scheduled(fixedDelay = 1000)
    public void expireOffers() {
        try {
            dispatchService.expireTimedOutOffers(BATCH_SIZE);
        } catch (Exception ex) {
            Throwable root = NestedExceptionUtils.getMostSpecificCause(ex);
            log.warn("Dispatch timeout sweeper cycle failed: {} (root cause: {}: {})",
                    ex.getMessage(), root.getClass().getSimpleName(), root.getMessage());
            log.debug("Dispatch timeout sweeper failure stack trace", ex);
        }
    }
}
