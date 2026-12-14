package com.kahua.tracker.controller;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void handleIllegalArgument_shouldReturn400BadRequest() {
        ResponseEntity<Map<String, String>> response = handler.handleIllegalArgument(
                new IllegalArgumentException("Invalid externalId"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).containsEntry("error", "Invalid externalId");
    }

    @Test
    void handleIllegalState_shouldReturn409Conflict() {
        ResponseEntity<Map<String, String>> response = handler.handleIllegalState(
                new IllegalStateException("Already claimed"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("error", "Already claimed");
    }

    @Test
    void handleDataIntegrity_shouldNotLeakSqlDetails() {
        ResponseEntity<Map<String, String>> response = handler.handleDataIntegrity(
                new DataIntegrityViolationException("ERROR: duplicate key value violates unique constraint \"uq_flow_tracking\""));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("error", "Database constraint violation");
        assertThat(response.getBody().get("error")).doesNotContain("uq_flow_tracking");
    }

    @Test
    void handleGeneralException_shouldNotLeakInternalMessage() {
        ResponseEntity<Map<String, String>> response = handler.handleGeneralException(
                new RuntimeException("Sensitive internal stack detail"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).containsEntry("error", "Internal server error");
        assertThat(response.getBody().get("error")).doesNotContain("Sensitive");
    }
}
