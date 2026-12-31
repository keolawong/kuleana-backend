package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.dto.AuthDtos;
import com.kuleanasystems.auth.entity.Organization;
import com.kuleanasystems.auth.entity.RefreshToken;
import com.kuleanasystems.auth.entity.User;
import com.kuleanasystems.auth.repository.AccessGroupRepository;
import com.kuleanasystems.auth.repository.OrganizationRepository;
import com.kuleanasystems.auth.repository.RefreshTokenRepository;
import com.kuleanasystems.auth.repository.UserAccessGroupRepository;
import com.kuleanasystems.auth.repository.UserRepository;
import com.kuleanasystems.auth.tracker.AuthTrackerEmitter;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.jwt.JwtTokenProvider;
import com.kuleanasystems.security.jwt.RsaKeyProvider;
import com.kuleanasystems.security.jwt.VerifiedTokenClaims;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthServiceV2Test {

    private UserRepository userRepo;
    private OrganizationRepository orgRepo;
    private RefreshTokenRepository refreshRepo;
    private AccessGroupRepository accessGroupRepo;
    private UserAccessGroupRepository userAccessGroupRepo;
    private CaptchaVerificationService captchaVerificationService;
    private EffectiveAccessService effectiveAccessService;
    private AuditLogService auditLogService;
    private AuthTrackerEmitter trackerEmitter;
    private JwtTokenProvider jwtTokenProvider;
    private PasswordEncoder passwordEncoder;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        userRepo = mock(UserRepository.class);
        orgRepo = mock(OrganizationRepository.class);
        refreshRepo = mock(RefreshTokenRepository.class);
        effectiveAccessService = mock(EffectiveAccessService.class);
        auditLogService = mock(AuditLogService.class);
        trackerEmitter = mock(AuthTrackerEmitter.class);
        jwtTokenProvider = new JwtTokenProvider(new RsaKeyProvider(), Duration.ofMinutes(15));
        passwordEncoder = new BCryptPasswordEncoder();
        accessGroupRepo = mock(AccessGroupRepository.class);
        userAccessGroupRepo = mock(UserAccessGroupRepository.class);
        captchaVerificationService = mock(CaptchaVerificationService.class);
        authService = new AuthService(
                userRepo, orgRepo, accessGroupRepo, userAccessGroupRepo,
                refreshRepo, effectiveAccessService, captchaVerificationService,
                auditLogService, trackerEmitter, jwtTokenProvider, passwordEncoder
        );
        when(refreshRepo.save(any(RefreshToken.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void loginMintsRs256TokenAndSetsHttpOnlyRefreshCookie() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        User user = User.builder()
                .id(userId).username("alice").displayName("Alice")
                .passwordHash(passwordEncoder.encode("Secret123!")).status("ACTIVE").build();

        when(userRepo.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(user));
        when(effectiveAccessService.resolvePlatformRoles(userId)).thenReturn(Set.of(PlatformRole.APP_USER));
        when(effectiveAccessService.resolveAuthorizedOrgs(userId, false)).thenReturn(List.of(
                new AuthDtos.OrganizationSummary(orgId, 1, "default-org", "Default Org", "ACTIVE", true, true)
        ));
        when(effectiveAccessService.compute(userId, orgId)).thenReturn(new EffectiveAccessService.ComputedAccess(
                Set.of(PlatformRole.APP_USER), false, false,
                List.of(new AuthDtos.OrganizationSummary(orgId, 1, "default-org", "Default Org", "ACTIVE", true, true)),
                Map.of(SubApp.TRACKER, AccessTier.OPERATOR),
                List.of(new AuthDtos.AccessibleAppSummary("tracker", "Tracker", "/tracker", "OPERATOR", 2)),
                List.of()
        ));

        MockHttpServletResponse resp = new MockHttpServletResponse();
        AuthDtos.SessionResponse session = authService.login(
                new AuthDtos.LoginRequest("alice", "Secret123!", null),
                new MockHttpServletRequest(), resp
        );

        assertThat(session.activeOrgId()).isEqualTo(orgId);
        assertThat(session.accessToken()).isNotBlank();
        VerifiedTokenClaims verified = jwtTokenProvider.verify(session.accessToken());
        assertThat(verified.userId()).isEqualTo(userId);
        assertThat(verified.activeOrgId()).isEqualTo(orgId);
        assertThat(verified.apps()).containsEntry(SubApp.TRACKER, AccessTier.OPERATOR);
        assertThat(resp.getHeader(HttpHeaders.SET_COOKIE)).contains("kule_refresh=").contains("HttpOnly");
        verify(auditLogService).record(eq(userId), eq("alice"), eq("LOGIN"), isNull(), eq(orgId),
                eq("USER"), eq(userId), eq(false), isNull(), isNull(), isNull(), any());
        verify(trackerEmitter).emitLoginSucceeded(orgId, userId);
    }

    @Test
    void switchOrgReturnsIdentical403ForUnknownOrUnauthorizedOrg() {
        UUID userId = UUID.randomUUID();
        UUID currentOrg = UUID.randomUUID();
        UUID unknownOrg = UUID.randomUUID();
        UUID unauthorizedOrg = UUID.randomUUID();
        User user = User.builder().id(userId).username("alice").status("ACTIVE").build();
        OrgContext ctx = new OrgContext(userId, "alice", currentOrg, false, false,
                Set.of(PlatformRole.APP_USER), Map.of(), List.of());

        when(userRepo.findById(userId)).thenReturn(Optional.of(user));
        when(effectiveAccessService.resolvePlatformRoles(userId)).thenReturn(Set.of(PlatformRole.APP_USER));
        when(effectiveAccessService.resolveDirectOrgIds(userId)).thenReturn(Set.of(currentOrg));
        when(orgRepo.findById(unknownOrg)).thenReturn(Optional.empty());
        when(orgRepo.findById(unauthorizedOrg)).thenReturn(Optional.of(
                Organization.builder().id(unauthorizedOrg).slug("secret").name("Secret Org").status("ACTIVE").build()
        ));

        Throwable ex1 = null;
        try {
            authService.switchOrg(ctx, new AuthDtos.SwitchOrgRequest(unknownOrg, null),
                    new MockHttpServletRequest(), new MockHttpServletResponse());
        } catch (ResponseStatusException e) {
            ex1 = e;
        }
        Throwable ex2 = null;
        try {
            authService.switchOrg(ctx, new AuthDtos.SwitchOrgRequest(unauthorizedOrg, null),
                    new MockHttpServletRequest(), new MockHttpServletResponse());
        } catch (ResponseStatusException e) {
            ex2 = e;
        }

        assertThat(ex1).isInstanceOf(ResponseStatusException.class);
        assertThat(ex2).isInstanceOf(ResponseStatusException.class);
        assertThat(((ResponseStatusException) ex1).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(((ResponseStatusException) ex2).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(((ResponseStatusException) ex1).getReason()).isEqualTo(((ResponseStatusException) ex2).getReason());
    }

    @Test
    void superAdminActAsRequiresReasonAndSetsActAsFlag() {
        UUID userId = UUID.randomUUID();
        UUID targetOrg = UUID.randomUUID();
        User user = User.builder().id(userId).username("super").status("ACTIVE").build();
        OrgContext ctx = new OrgContext(userId, "super", null, false, true,
                Set.of(PlatformRole.KULE_SUPER_ADMIN), Map.of(), List.of());

        when(userRepo.findById(userId)).thenReturn(Optional.of(user));
        when(effectiveAccessService.resolvePlatformRoles(userId)).thenReturn(Set.of(PlatformRole.KULE_SUPER_ADMIN));
        when(effectiveAccessService.resolveDirectOrgIds(userId)).thenReturn(Set.of());
        when(orgRepo.findById(targetOrg)).thenReturn(Optional.of(
                Organization.builder().id(targetOrg).slug("balloon").name("Balloon Fiesta").status("ACTIVE").build()
        ));
        when(effectiveAccessService.compute(userId, targetOrg)).thenReturn(new EffectiveAccessService.ComputedAccess(
                Set.of(PlatformRole.KULE_SUPER_ADMIN), true, true, List.of(), Map.of(), List.of(), List.of()
        ));

        // Blank reason -> 400
        assertThatThrownBy(() -> authService.switchOrg(
                ctx, new AuthDtos.SwitchOrgRequest(targetOrg, "   "),
                new MockHttpServletRequest(), new MockHttpServletResponse()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("reason");

        // Valid reason -> actAs=true + ACT_AS_START audit log
        AuthDtos.SessionResponse session = authService.switchOrg(
                ctx, new AuthDtos.SwitchOrgRequest(targetOrg, "Support ticket #123"),
                new MockHttpServletRequest(), new MockHttpServletResponse()
        );
        assertThat(session.actAs()).isTrue();
        assertThat(session.activeOrgId()).isEqualTo(targetOrg);
        assertThat(jwtTokenProvider.verify(session.accessToken()).actAs()).isTrue();
        verify(auditLogService).record(eq(userId), eq("super"), eq("ACT_AS_START"),
                isNull(), eq(targetOrg), eq("ORGANIZATION"), eq(targetOrg),
                eq(true), eq("Support ticket #123"), isNull(), isNull(), any());
        verify(trackerEmitter).emitActAsStarted(targetOrg, userId);
    }

    @Test
    void tokenRevocationCheckerRejectsTokensIssuedBeforeTokensValidAfter() {
        UUID userId = UUID.randomUUID();
        OffsetDateTime cutoff = OffsetDateTime.now(ZoneOffset.UTC);
        when(userRepo.findById(userId)).thenReturn(Optional.of(
                User.builder().id(userId).status("ACTIVE").tokensValidAfter(cutoff).build()
        ));

        UserTokenRevocationChecker checker = new UserTokenRevocationChecker(userRepo, refreshRepo);
        assertThat(checker.isRevoked(userId, "jti-1", cutoff.toInstant().minusSeconds(5))).isTrue();
        assertThat(checker.isRevoked(userId, "jti-2", cutoff.toInstant().plusSeconds(5))).isFalse();
    }

    @Test
    void refreshDetectsReuseRevokesFamilyAndEnforcesAbsoluteActAsExpiry() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID familyId = UUID.randomUUID();
        String raw = "rotated-token";
        String hash = sha256(raw);

        RefreshToken revoked = RefreshToken.builder()
                .id(UUID.randomUUID()).userId(userId).tokenHash(hash)
                .tokenFamilyId(familyId).activeOrgId(orgId)
                .revokedAt(OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1))
                .expiresAt(OffsetDateTime.now(ZoneOffset.UTC).plusHours(1)).build();
        RefreshToken siblingActive = RefreshToken.builder()
                .id(UUID.randomUUID()).userId(userId).tokenHash("other")
                .tokenFamilyId(familyId).activeOrgId(orgId)
                .expiresAt(OffsetDateTime.now(ZoneOffset.UTC).plusHours(1)).build();

        when(refreshRepo.findByTokenHash(hash)).thenReturn(Optional.of(revoked));
        when(refreshRepo.findByTokenFamilyIdAndRevokedAtIsNull(familyId)).thenReturn(List.of(siblingActive));

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new jakarta.servlet.http.Cookie(AuthService.REFRESH_COOKIE_NAME, raw));

        assertThatThrownBy(() -> authService.refresh(req, new MockHttpServletResponse()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("reuse detected");
        assertThat(siblingActive.getRevokedAt()).isNotNull();
        verify(trackerEmitter).emitTokenReuseRevocation(eq(orgId), eq(userId), eq(revoked.getId()), eq(familyId), eq(1));

        // Expired act-as token is rejected
        String raw2 = "expired-act-as";
        String hash2 = sha256(raw2);
        RefreshToken expiredActAs = RefreshToken.builder()
                .id(UUID.randomUUID()).userId(userId).tokenHash(hash2)
                .tokenFamilyId(UUID.randomUUID()).activeOrgId(orgId)
                .actAs(true)
                .actAsExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(10))
                .expiresAt(OffsetDateTime.now(ZoneOffset.UTC).plusHours(1)).build();
        when(refreshRepo.findByTokenHash(hash2)).thenReturn(Optional.of(expiredActAs));

        MockHttpServletRequest req2 = new MockHttpServletRequest();
        req2.setCookies(new jakarta.servlet.http.Cookie(AuthService.REFRESH_COOKIE_NAME, raw2));

        assertThatThrownBy(() -> authService.refresh(req2, new MockHttpServletResponse()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Act-As session expired");
    }

    @Test
    void loginLocksAccountAfterFiveFailedAttempts() {
        User user = User.builder()
                .id(UUID.randomUUID()).username("brute").passwordHash(passwordEncoder.encode("Correct123!"))
                .status("ACTIVE").failedLoginAttempts(4).lockoutRound(0).build();
        when(userRepo.findByUsernameIgnoreCase("brute")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> authService.login(
                new AuthDtos.LoginRequest("brute", "Wrong!", null),
                new MockHttpServletRequest(), new MockHttpServletResponse()))
                .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class);

        assertThat(user.getFailedLoginAttempts()).isEqualTo(5);
        assertThat(user.getAccountLockedUntil()).isNotNull().isAfter(OffsetDateTime.now(ZoneOffset.UTC));
        verify(trackerEmitter).emitAccountLocked(isNull(), eq(user.getId()), eq(5), eq(1));
        verify(trackerEmitter).emitLoginFailed(isNull(), eq(user.getId()), eq("INVALID_CREDENTIALS"));
    }

    @Test
    void loginEmitsFailureWithNullUserIdWhenUserNotFound() {
        when(userRepo.findByUsernameIgnoreCase("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(
                new AuthDtos.LoginRequest("ghost", "Wrong!", null),
                new MockHttpServletRequest(), new MockHttpServletResponse()))
                .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class);

        verify(trackerEmitter).emitLoginFailed(isNull(), isNull(), eq("INVALID_CREDENTIALS"));
    }

    @Test
    void registerEmitsUserAccessProvisionedWhenInitialOrgGroupAssigned() {
        UUID orgId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        when(captchaVerificationService.verifyCaptcha(any(), any())).thenReturn(true);
        when(userRepo.findByUsernameIgnoreCase("newreg")).thenReturn(Optional.empty());
        when(userRepo.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(UUID.randomUUID());
            return u;
        });
        when(orgRepo.findBySlugIgnoreCase("test-org")).thenReturn(Optional.of(
                Organization.builder().id(orgId).slug("test-org").name("Test Org").status("ACTIVE").build()
        ));
        when(accessGroupRepo.findByOrgIdAndSlugIgnoreCase(orgId, "members")).thenReturn(Optional.of(
                com.kuleanasystems.auth.entity.AccessGroup.builder()
                        .id(groupId).orgId(orgId).slug("members").isActive(true).build()
        ));

        AuthDtos.RegisterResponse resp = authService.register(
                new AuthDtos.RegisterRequest("newreg", "StrongPass9!#", "Pat", "Lee", "access", "test-org", "captcha-ok", List.of()),
                new MockHttpServletRequest()
        );

        verify(trackerEmitter).emitUserCreated(eq(orgId), eq(resp.id()), eq(resp.id()), eq(false), eq(List.of(groupId)), eq("SELF_REGISTER"));
        verify(trackerEmitter).emitUserAccessProvisioned(eq(orgId), eq(resp.id()), eq(resp.id()), eq(List.of(groupId)), eq("SELF_REGISTER"));
    }

    private static String sha256(String value) {
        try {
            var md = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(md.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
