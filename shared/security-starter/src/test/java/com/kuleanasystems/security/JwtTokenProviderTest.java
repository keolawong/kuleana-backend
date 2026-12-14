package com.kuleanasystems.security;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenProviderTest {

    private static final String VALID_SECRET = "0123456789abcdef0123456789abcdef-super-secret-key";

    private JwtTokenProvider createProvider(String secret, int expirationMs) {
        JwtTokenProvider provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret", secret);
        ReflectionTestUtils.setField(provider, "jwtExpirationMs", expirationMs);
        provider.init();
        return provider;
    }

    @Test
    void initFailsFastWhenSecretIsMissingOrBlank() {
        JwtTokenProvider nullProvider = new JwtTokenProvider();
        ReflectionTestUtils.setField(nullProvider, "jwtSecret", null);
        assertThatThrownBy(nullProvider::init)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.jwtSecret");

        JwtTokenProvider blankProvider = new JwtTokenProvider();
        ReflectionTestUtils.setField(blankProvider, "jwtSecret", "   ");
        assertThatThrownBy(blankProvider::init)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.jwtSecret");
    }

    @Test
    void initFailsFastWhenSecretIsShorterThan32Bytes() {
        JwtTokenProvider shortProvider = new JwtTokenProvider();
        ReflectionTestUtils.setField(shortProvider, "jwtSecret", "too-short-secret-12345");
        assertThatThrownBy(shortProvider::init)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }

    @Test
    void generateAndValidateTokenWithClaims() {
        JwtTokenProvider provider = createProvider(VALID_SECRET, 60_000);
        String token = provider.generateToken("alice", "ROLE_ADMIN,ASSET-READ", "org-1", "org-1,org-2");

        assertThat(provider.validateJwtToken(token)).isTrue();
        assertThat(provider.getUsernameFromJwtToken(token)).isEqualTo("alice");
        assertThat(provider.getRolesFromJwtToken(token)).isEqualTo("ROLE_ADMIN,ASSET-READ");
        assertThat(provider.getActiveOrgIdFromJwtToken(token)).isEqualTo("org-1");
        assertThat(provider.getOrgIdsFromJwtToken(token)).containsExactly("org-1", "org-2");

        Claims claims = provider.getClaimsFromJwtToken(token);
        assertThat(claims.getIssuedAt()).isNotNull();
        assertThat(claims.getExpiration()).isAfter(claims.getIssuedAt());
    }

    @Test
    void rejectsExpiredOrTamperedOrMalformedTokens() {
        JwtTokenProvider expiredProvider = createProvider(VALID_SECRET, -1_000);
        String expiredToken = expiredProvider.generateToken("alice", "ROLE_USER");
        assertThat(expiredProvider.validateJwtToken(expiredToken)).isFalse();

        JwtTokenProvider provider = createProvider(VALID_SECRET, 60_000);
        String validToken = provider.generateToken("alice", "ROLE_USER");
        String tampered = validToken.substring(0, validToken.length() - 4) + "XXXX";
        assertThat(provider.validateJwtToken(tampered)).isFalse();
        assertThat(provider.validateJwtToken("not-a-jwt")).isFalse();
        assertThat(provider.validateJwtToken("")).isFalse();
    }
}
