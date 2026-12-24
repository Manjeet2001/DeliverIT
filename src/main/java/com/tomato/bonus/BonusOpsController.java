package com.tomato.bonus;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops")
@Tag(name = "Bonus: Surge & Batching")
public class BonusOpsController {

    private final SurgeService surgeService;
    private final BatchingService batchingService;

    public BonusOpsController(SurgeService surgeService, BatchingService batchingService) {
        this.surgeService = surgeService;
        this.batchingService = batchingService;
    }

    @GetMapping("/surge")
    @Operation(summary = "Inspect live demand/supply surge multiplier")
    public SurgeService.SurgeSnapshot getSurge() {
        return surgeService.currentSurge();
    }

    @GetMapping("/batches")
    @Operation(summary = "List active 2-order batched routes currently assigned to riders")
    public Map<String, List<BatchingService.ActiveBatch>> getBatches() {
        return Map.of("batches", batchingService.listActiveBatches());
    }
}
