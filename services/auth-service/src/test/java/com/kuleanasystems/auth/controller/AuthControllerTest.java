package com.kuleanasystems.auth.controller;

import com.kuleanasystems.auth.entity.User;
import com.kuleanasystems.auth.entity.UserSecurityQuestion;
import com.kuleanasystems.auth.exception.GlobalExceptionHandler;
import com.kuleanasystems.auth.repository.UserApplicationRepository;
import com.kuleanasystems.auth.repository.UserRepository;
import com.kuleanasystems.auth.repository.UserRoleRepository;
import com.kuleanasystems.auth.repository.UserSecurityQuestionRepository;
import com.kuleanasystems.auth.service.AuthService;
import com.kuleanasystems.auth.service.TokenBlacklistService;
import com.kuleanasystems.auth.service.TokenRevocationService;
import com.kuleanasystems.auth.service.UserAuthCacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthControllerTest {

    private MockMvc mockMvc;
    private UserRepository userRepository;
    private UserSecurityQuestionRepository userSecurityQuestionRepository;
    private UserApplicationRepository userApplicationRepository;
    private UserRoleRepository userRoleRepository;
    private PasswordEncoder passwordEncoder;
    private AuthService authService;
    private UserAuthCacheService userAuthCacheService;
    private TokenRevocationService tokenRevocationService;
    private TokenBlacklistService tokenBlacklistService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        userSecurityQuestionRepository = mock(UserSecurityQuestionRepository.class);
        userApplicationRepository = mock(UserApplicationRepository.class);
        userRoleRepository = mock(UserRoleRepository.class);
        passwordEncoder = new BCryptPasswordEncoder();
        authService = mock(AuthService.class);
        userAuthCacheService = mock(UserAuthCacheService.class);
        tokenRevocationService = mock(TokenRevocationService.class);
        tokenBlacklistService = mock(TokenBlacklistService.class);

        AuthController controller = new AuthController();
        ReflectionTestUtils.setField(controller, "userRepository", userRepository);
        ReflectionTestUtils.setField(controller, "userSecurityQuestionRepository", userSecurityQuestionRepository);
        ReflectionTestUtils.setField(controller, "userApplicationRepository", userApplicationRepository);
        ReflectionTestUtils.setField(controller, "userRoleRepository", userRoleRepository);
        ReflectionTestUtils.setField(controller, "passwordEncoder", passwordEncoder);
        ReflectionTestUtils.setField(controller, "authService", authService);
        ReflectionTestUtils.setField(controller, "userAuthCacheService", userAuthCacheService);
        ReflectionTestUtils.setField(controller, "tokenRevocationService", tokenRevocationService);
        ReflectionTestUtils.setField(controller, "tokenBlacklistService", tokenBlacklistService);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void changePasswordRequiresValidCurrentPassword() throws Exception {
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("alice")
                .firstName("Alice")
                .lastName("Smith")
                .passwordHash(passwordEncoder.encode("OldPass!123456"))
                .build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));

        Authentication auth = new UsernamePasswordAuthenticationToken(
                "alice", null, List.of(new SimpleGrantedAuthority("ROLE_USER")));

        // Missing currentPassword -> 400 validation error
        mockMvc.perform(post("/api/auth/change-password")
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"NewValid!Pass123\"}"))
                .andExpect(status().isBadRequest());

        // Wrong currentPassword -> 400
        mockMvc.perform(post("/api/auth/change-password")
                        .principal(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"WrongPass!123\",\"newPassword\":\"NewValid!Pass123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Current password is incorrect."));

        verify(userRepository, never()).save(any());

        // Correct currentPassword -> 200 + revokes token and evicts user
        mockMvc.perform(post("/api/auth/change-password")
                        .principal(auth)
                        .header("Authorization", "Bearer active-jwt-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"OldPass!123456\",\"newPassword\":\"NewValid!Pass123\"}"))
                .andExpect(status().isOk());

        verify(userRepository).save(user);
        verify(userAuthCacheService).evictUser("alice");
        verify(tokenRevocationService).revokeToken(eq("active-jwt-token"), any());
        assertThat(passwordEncoder.matches("NewValid!Pass123", user.getPasswordHash())).isTrue();
    }

    @Test
    void resetPasswordRejectsDuplicateSecurityQuestions() throws Exception {
        UUID userId = UUID.randomUUID();
        User user = User.builder()
                .id(userId)
                .username("alice")
                .firstName("Alice")
                .lastName("Smith")
                .passwordHash(passwordEncoder.encode("OldPass!123456"))
                .lockoutRound(1)
                .build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(userSecurityQuestionRepository.findByUserId(userId)).thenReturn(List.of(
                UserSecurityQuestion.builder()
                        .question("What was the name of your first pet?")
                        .answerHash(passwordEncoder.encode("fluffy"))
                        .build(),
                UserSecurityQuestion.builder()
                        .question("What city were you born in?")
                        .answerHash(passwordEncoder.encode("honolulu"))
                        .build()
        ));

        // Submitting the same known question twice must NOT reach 2 verified answers
        String duplicatePayload = """
                {
                  "username": "alice",
                  "newPassword": "NewValid!Pass123",
                  "answers": [
                    {"question": "What was the name of your first pet?", "answer": "Fluffy"},
                    {"question": "What was the name of your first pet?", "answer": "fluffy"}
                  ]
                }
                """;

        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(duplicatePayload))
                .andExpect(status().isBadRequest());

        verify(authService).handleFailedLogin("alice");
        verify(userRepository, never()).save(any());
    }

    @Test
    void resetPasswordBlocksPermanentlyLockedAccount() throws Exception {
        UUID userId = UUID.randomUUID();
        User user = User.builder()
                .id(userId)
                .username("lockeduser")
                .firstName("Locked")
                .lastName("User")
                .passwordHash(passwordEncoder.encode("OldPass!123456"))
                .lockoutRound(3)
                .accountLockedUntil(OffsetDateTime.parse("9999-12-31T23:59:59Z"))
                .build();
        when(userRepository.findByUsername("lockeduser")).thenReturn(Optional.of(user));

        String validPayload = """
                {
                  "username": "lockeduser",
                  "newPassword": "NewValid!Pass123",
                  "answers": [
                    {"question": "Q1", "answer": "A1"},
                    {"question": "Q2", "answer": "A2"}
                  ]
                }
                """;

        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isLocked());

        assertThat(user.getLockoutRound()).isEqualTo(3);
        verify(userRepository, never()).save(any());
    }

    @Test
    void resetPasswordSucceedsWithTwoDistinctCorrectAnswers() throws Exception {
        UUID userId = UUID.randomUUID();
        User user = User.builder()
                .id(userId)
                .username("alice")
                .firstName("Alice")
                .lastName("Smith")
                .passwordHash(passwordEncoder.encode("OldPass!123456"))
                .lockoutRound(1)
                .build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(userSecurityQuestionRepository.findByUserId(userId)).thenReturn(List.of(
                UserSecurityQuestion.builder()
                        .question("What was the name of your first pet?")
                        .answerHash(passwordEncoder.encode("fluffy"))
                        .build(),
                UserSecurityQuestion.builder()
                        .question("What city were you born in?")
                        .answerHash(passwordEncoder.encode("honolulu"))
                        .build()
        ));

        String validPayload = """
                {
                  "username": "alice",
                  "newPassword": "NewValid!Pass123",
                  "answers": [
                    {"question": "What was the name of your first pet?", "answer": "Fluffy"},
                    {"question": "What city were you born in?", "answer": "Honolulu"}
                  ]
                }
                """;

        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isOk());

        assertThat(user.getLockoutRound()).isEqualTo(0);
        assertThat(passwordEncoder.matches("NewValid!Pass123", user.getPasswordHash())).isTrue();
        verify(userRepository).save(user);
        verify(userAuthCacheService).evictUser("alice");
    }

    @Test
    void meEndpointDoesNotGrantHardcodedKeolawongBackdoorApps() throws Exception {
        UUID userId = UUID.randomUUID();
        User user = User.builder()
                .id(userId)
                .username("keolawong")
                .firstName("Keola")
                .lastName("Wong")
                .passwordHash("hash")
                .build();
        when(userRepository.findByUsername("keolawong")).thenReturn(Optional.of(user));
        when(userRoleRepository.findByUserId(userId)).thenReturn(List.of());
        when(userApplicationRepository.findByUserId(userId)).thenReturn(List.of());
        when(userSecurityQuestionRepository.findByUserId(userId)).thenReturn(List.of());

        Authentication auth = new UsernamePasswordAuthenticationToken(
                "keolawong", null, List.of(new SimpleGrantedAuthority("ROLE_USER")));

        mockMvc.perform(get("/api/auth/me").principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.apps").isEmpty());
    }
}
