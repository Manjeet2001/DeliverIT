package com.tomato.eval;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true")
@Tag(name = "Evaluation Hooks")
public class EvalActorsController {

    private final EvalActorsService evalActorsService;

    public EvalActorsController(EvalActorsService evalActorsService) {
        this.evalActorsService = evalActorsService;
    }

    @PostMapping("/actors")
    @SecurityRequirements
    @Operation(summary = "Provision test riders, restaurants, and customers (enabled via EVAL_HOOKS_ENABLED=true)")
    public EvalDtos.CreateActorsResponse createActors(@Valid @RequestBody EvalDtos.CreateActorsRequest request) {
        return evalActorsService.createActors(request);
    }
}
