package com.kahua.registration.controller;

import com.kahua.registration.service.RegistrationOutboxService;
import com.kuleanasystems.security.InternalApiKeyValidator;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpClientErrorException;

import java.util.NoSuchElementException;
import java.util.UUID;

@RestController
@RequestMapping("/api/internal/tasks")
@RequiredArgsConstructor
@Slf4j
public class InternalTaskController {

    private final RegistrationOutboxService outboxService;

    @Value("${security.internal-task-api-key}")
    private String internalApiKey;

    @PostMapping("/process-outbox/{id}")
    public ResponseEntity<Void> processOutbox(
            @PathVariable("id") UUID id,
            @RequestHeader(value = "X-Internal-Task-Key", required = false) String taskKey,
            @RequestHeader(value = "X-CloudTasks-TaskRetryCount", required = false, defaultValue = "0") int retryCount) {

        if (!InternalApiKeyValidator.isValid(internalApiKey, taskKey)) {
            log.warn("Unauthorized internal task access attempt");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        try {
            outboxService.processOutboxRecord(id, retryCount);
            return ResponseEntity.ok().build();
        } catch (IllegalArgumentException | HttpClientErrorException e) {
            log.error("Permanent/non-retryable error executing outbox task [{}]", id, e);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        } catch (EntityNotFoundException | NoSuchElementException e) {
            log.error("Missing resource while executing outbox task [{}]", id, e);
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        } catch (Exception e) {
            log.error("Failed executing outbox task [{}]", id, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }
}
