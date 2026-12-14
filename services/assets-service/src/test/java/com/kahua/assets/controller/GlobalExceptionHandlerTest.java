package com.kahua.assets.controller;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void handleIllegalState_shouldReturn409Conflict() {
        ResponseEntity<Map<String, String>> response = handler.handleIllegalState(
                new IllegalStateException("Cannot edit a cash bank that is currently assigned."));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("error", "Cannot edit a cash bank that is currently assigned.");
    }

    @Test
    void handleDataIntegrity_shouldNotLeakSqlDetails() {
        ResponseEntity<Map<String, String>> response = handler.handleDataIntegrity(
                new DataIntegrityViolationException("ERROR: duplicate key value violates unique constraint \"uq_secret_table\""));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("error", "Database constraint violation");
        assertThat(response.getBody().get("error")).doesNotContain("uq_secret_table");
    }

    @Test
    void handleGeneralException_shouldNotLeakInternalMessage() {
        ResponseEntity<Map<String, String>> response = handler.handleGeneralException(
                new RuntimeException("JDBC connection failed to 10.0.0.5:5432"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).containsEntry("error", "Internal server error");
        assertThat(response.getBody().get("error")).doesNotContain("10.0.0.5");
    }
}
