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
        InternalServiceAuthFilter filter = new InternalServiceAuthFilter("super-secret-internal-key-123");

        MockHttpServletRequest validReq = new MockHttpServletRequest("POST", "/api/internal/tasks/sync");
        validReq.addHeader(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "super-secret-internal-key-123");
        filter.doFilter(validReq, new MockHttpServletResponse(), mock(FilterChain.class));

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getAuthorities()).extracting("authority").containsExactly("ROLE_SERVICE");

        SecurityContextHolder.clearContext();

        MockHttpServletRequest badReq = new MockHttpServletRequest("POST", "/api/internal/tasks/sync");
        badReq.addHeader(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "wrong-key");
        filter.doFilter(badReq, new MockHttpServletResponse(), mock(FilterChain.class));
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
