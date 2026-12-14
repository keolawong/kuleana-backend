package com.kuleanasystems.auth.exception;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void sanitizesDataIntegrityViolationWithoutLeakingSql() {
        DataIntegrityViolationException ex = new DataIntegrityViolationException(
                "could not execute statement",
                new RuntimeException("ERROR: duplicate key value violates unique constraint \"uk_users_username\" in schema auth")
        );

        ProblemDetail problem = handler.handleDataIntegrity(ex);

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(problem.getDetail()).doesNotContain("uk_users_username").doesNotContain("schema auth");
    }

    @Test
    void sanitizesGenericExceptionsWithoutLeakingInternalDetails() {
        ProblemDetail problem = handler.handleGeneric(new RuntimeException("Sensitive internal DB host ep-secret.neon.tech"));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        assertThat(problem.getDetail()).isEqualTo("An unexpected error occurred.");
    }

    @Test
    void mapsAuthAndDomainExceptionsToProperStatuses() {
        assertThat(handler.handleBadCredentials(new BadCredentialsException("bad")).getStatus())
                .isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(handler.handleAccessDenied(new AccessDeniedException("denied")).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(handler.handleIllegalArgument(new IllegalArgumentException("Invalid input")).getStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(handler.handleIllegalState(new IllegalStateException("Already processed")).getStatus())
                .isEqualTo(HttpStatus.CONFLICT.value());
    }
}
