package com.kahua.registration.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void handleNoResourceFoundReturns404InsteadOf500() {
        NoResourceFoundException ex = new NoResourceFoundException(
            HttpMethod.POST,
            "api/internal/registration/replay-ringside-sync",
            "/api/internal/registration/replay-ringside-sync"
        );

        ResponseEntity<Map<String, String>> response = handler.handleNoResourceFound(ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).containsKey("error");
        assertThat(response.getBody().get("error")).contains("replay-ringside-sync");
    }
}
