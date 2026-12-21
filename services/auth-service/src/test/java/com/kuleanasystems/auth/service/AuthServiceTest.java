package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.entity.User;
import com.kuleanasystems.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthServiceTest {

    private UserRepository userRepository;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        authService = new AuthService();
        ReflectionTestUtils.setField(authService, "userRepository", userRepository);
    }

    @Test
    void escalatesLockoutRoundsToPermanentLockout() {
        User user = User.builder()
                .username("alice")
                .passwordHash("hash")
                .failedLoginAttempts(4)
                .lockoutRound(0)
                .build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));

        // 5th failure in round 0 -> round 1 (15m lock)
        authService.handleFailedLogin("alice");
        assertThat(user.getLockoutRound()).isEqualTo(1);
        assertThat(user.getFailedLoginAttempts()).isEqualTo(0);
        assertThat(user.getAccountLockedUntil()).isAfter(OffsetDateTime.now());

        // Simulate lock expired, then 3 failures in round 1 -> round 2
        user.setAccountLockedUntil(OffsetDateTime.now().minusMinutes(1));
        user.setFailedLoginAttempts(2);
        authService.handleFailedLogin("alice");
        assertThat(user.getLockoutRound()).isEqualTo(2);

        // Simulate lock expired, then 3 failures in round 2 -> round 3 (permanent)
        user.setAccountLockedUntil(OffsetDateTime.now().minusMinutes(1));
        user.setFailedLoginAttempts(2);
        authService.handleFailedLogin("alice");
        assertThat(user.getLockoutRound()).isEqualTo(3);

        assertThatThrownBy(() -> authService.checkLockoutAndExpiration(user))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("permanently locked");
    }
}
