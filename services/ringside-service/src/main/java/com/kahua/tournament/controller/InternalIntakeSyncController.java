package com.kahua.tournament.controller;

import com.kahua.tournament.service.IntakeIntegrationService;
import com.kuleanasystems.security.InternalApiKeyValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/internal/tournaments")
@RequiredArgsConstructor
public class InternalIntakeSyncController {

    private final IntakeIntegrationService intakeIntegrationService;

    @Value("${security.internal-task-api-key}")
    private String internalApiKey;

    @PostMapping("/intake-sync")
    public ResponseEntity<Map<String, Object>> syncFromIntake(
        @RequestHeader(value = "X-Internal-Task-Key", required = false) String taskKey,
        @RequestHeader(value = "X-Internal-Api-Key", required = false) String apiKey,
        @RequestBody IntakeIntegrationService.IntakeSyncRequest request
    ) {
        String provided = taskKey != null && !taskKey.isBlank() ? taskKey : apiKey;
        if (!InternalApiKeyValidator.isValid(internalApiKey, provided)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid internal API key");
        }
        return ResponseEntity.ok(intakeIntegrationService.processIntakeSync(request));
    }
}
