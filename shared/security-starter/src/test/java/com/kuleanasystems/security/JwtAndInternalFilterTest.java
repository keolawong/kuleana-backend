package com.kuleanasystems.security;

import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.jwt.JwksJwtVerifier;
import com.kuleanasystems.security.jwt.JwtAuthenticationFilter;
import com.kuleanasystems.security.jwt.JwtTokenProvider;
import com.kuleanasystems.security.jwt.RsaKeyProvider;
import com.kuleanasystems.security.jwt.TokenClaims;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JwtAndInternalFilterTest {

    private JwtTokenProvider signer;
    private JwksJwtVerifier verifier;
    private TokenRevocationChecker revocationChecker;
    private JwtAuthenticationFilter jwtFilter;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        RsaKeyProvider keys = new RsaKeyProvider();
        signer = new JwtTokenProvider(keys, Duration.ofMinutes(15));
        verifier = new JwksJwtVerifier(keys.getKeyId(), keys.getPublicKey());
        revocationChecker = mock(TokenRevocationChecker.class);
        jwtFilter = new JwtAuthenticationFilter(verifier, revocationChecker);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void jwtFilterAuthenticatesBearerTokenAndPopulatesOrgContext() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        String token = signer.generateToken(new TokenClaims(
                userId, "alice", orgId, false, false,
                Set.of(PlatformRole.ORG_ADMIN), Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN), List.of()
        ));
        when(revocationChecker.isRevoked(eq(userId), any(), any())).thenReturn(false);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        jwtFilter.doFilter(req, resp, chain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getName()).isEqualTo("alice");
        assertThat(auth.getAuthorities()).extracting("authority")
                .contains("ROLE_ORG_ADMIN", "APP_ACCESS_ORG_ADMIN");
        assertThat(auth.getDetails()).isInstanceOf(OrgContext.class);
        assertThat(((OrgContext) auth.getDetails()).activeOrgId()).isEqualTo(orgId);
        verify(chain).doFilter(req, resp);
    }

    @Test
    void jwtFilterRejectsCookieBorneTokenWhenCsrfDisabled() throws Exception {
        UUID userId = UUID.randomUUID();
        String token = signer.generateToken(new TokenClaims(
                userId, "bob", UUID.randomUUID(), false, false,
                Set.of(PlatformRole.APP_USER), Map.of(SubApp.TRACKER, AccessTier.VIEWER), List.of()
        ));
        when(revocationChecker.isRevoked(eq(userId), any(), any())).thenReturn(false);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie("jwt", token));
        MockHttpServletResponse resp = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        jwtFilter.doFilter(req, resp, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void jwtFilterRejectsRevokedToken() throws Exception {
        UUID userId = UUID.randomUUID();
        String token = signer.generateToken(new TokenClaims(
                userId, "revoked-user", UUID.randomUUID(), false, false,
                Set.of(PlatformRole.APP_USER), Map.of(), List.of()
        ));
        when(revocationChecker.isRevoked(eq(userId), any(), any())).thenReturn(true);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        jwtFilter.doFilter(req, resp, mock(FilterChain.class));

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void internalServiceAuthFilterGrantsRoleServiceOnlyOnMatchingKey() throws Exception {
        String validKey = "super-secret-internal-key-123";
        InternalServiceAuthFilter filter = new InternalServiceAuthFilter(validKey);

        for (String header : List.of(
                InternalServiceAuthFilter.HEADER_INTERNAL_KEY,
                InternalServiceAuthFilter.HEADER_INTERNAL_TASK_KEY,
                InternalServiceAuthFilter.HEADER_INTERNAL_API_KEY
        )) {
            SecurityContextHolder.clearContext();
            MockHttpServletRequest validReq = new MockHttpServletRequest("POST", "/api/internal/tasks/sync");
            validReq.addHeader(header, validKey);
            MockHttpServletResponse validResp = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(validReq, validResp, chain);

            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            assertThat(auth).isNotNull();
            assertThat(auth.getAuthorities()).extracting("authority").containsExactly("ROLE_SERVICE");
            verify(chain).doFilter(validReq, validResp);
        }

        SecurityContextHolder.clearContext();

        MockHttpServletRequest badReq = new MockHttpServletRequest("POST", "/api/internal/tasks/sync");
        badReq.addHeader(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "wrong-key");
        MockHttpServletResponse badResp = new MockHttpServletResponse();
        FilterChain badChain = mock(FilterChain.class);
        filter.doFilter(badReq, badResp, badChain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(badResp.getStatus()).isEqualTo(401);
        verify(badChain, org.mockito.Mockito.never()).doFilter(any(), any());

        MockHttpServletRequest missingReq = new MockHttpServletRequest("POST", "/api/internal/tasks/sync");
        MockHttpServletResponse missingResp = new MockHttpServletResponse();
        FilterChain missingChain = mock(FilterChain.class);
        filter.doFilter(missingReq, missingResp, missingChain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(missingResp.getStatus()).isEqualTo(401);
        verify(missingChain, org.mockito.Mockito.never()).doFilter(any(), any());

        InternalServiceAuthFilter shortKeyFilter = new InternalServiceAuthFilter("short-key");
        MockHttpServletRequest shortReq = new MockHttpServletRequest("POST", "/api/internal/tasks/sync");
        shortReq.addHeader(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "short-key");
        MockHttpServletResponse shortResp = new MockHttpServletResponse();
        shortKeyFilter.doFilter(shortReq, shortResp, mock(FilterChain.class));
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(shortResp.getStatus()).isEqualTo(401);
    }
}
