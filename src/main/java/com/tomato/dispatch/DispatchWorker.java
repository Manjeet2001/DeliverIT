package com.tomato.dispatch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
    private static final int BATCH_SIZE = 20;

    private final DispatchService dispatchService;

    public DispatchWorker(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @Scheduled(fixedDelayString = "${app.dispatch.worker-poll-interval-ms:1000}")
    public void pollDispatchQueue() {
        try {
            dispatchService.processPendingJobs(BATCH_SIZE);
        } catch (Exception ex) {
            log.warn("Dispatch worker cycle failed: {}", ex.getMessage());
        }
    }
}
