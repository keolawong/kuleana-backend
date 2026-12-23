package com.kuleanasystems.security.jwt;

import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.AssetGrant;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import com.sun.net.httpserver.HttpServer;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RsaKeyProviderAndJwtTest {

    private static String toJwkSetJson(Map<String, Object> jwkSet) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> keys = (List<Map<String, Object>>) jwkSet.get("keys");
        Map<String, Object> jwk = keys.get(0);
        return String.format(
                "{\"keys\":[{\"kty\":\"%s\",\"use\":\"%s\",\"alg\":\"%s\",\"kid\":\"%s\",\"n\":\"%s\",\"e\":\"%s\"}]}",
                jwk.get("kty"), jwk.get("use"), jwk.get("alg"), jwk.get("kid"), jwk.get("n"), jwk.get("e")
        );
    }

    @Test
    void ephemeralKeyProviderExposesValidRfc7517JwkSet() {
        RsaKeyProvider provider = new RsaKeyProvider();
        assertThat(provider.canSign()).isTrue();
        assertThat(provider.getKeyId()).startsWith("kule-");

        Map<String, Object> jwkSet = provider.getJwkSet();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> keys = (List<Map<String, Object>>) jwkSet.get("keys");
        assertThat(keys).hasSize(1);
        Map<String, Object> jwk = keys.get(0);
        assertThat(jwk.get("kty")).isEqualTo("RSA");
        assertThat(jwk.get("use")).isEqualTo("sig");
        assertThat(jwk.get("alg")).isEqualTo("RS256");
        assertThat(jwk.get("kid")).isEqualTo(provider.getKeyId());
        assertThat(jwk.get("n")).asString().isNotBlank();
        assertThat(jwk.get("e")).asString().isNotBlank();
    }

    @Test
    void loadsConfiguredPemKeyPairIncludingEscapedNewlines() {
        RsaKeyProvider source = new RsaKeyProvider();
        String privatePem = "-----BEGIN PRIVATE KEY-----\\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                        .encodeToString(source.getPrivateKey().getEncoded()).replace("\n", "\\n")
                + "\\n-----END PRIVATE KEY-----";
        String publicPem = "-----BEGIN PUBLIC KEY-----\\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                        .encodeToString(source.getPublicKey().getEncoded()).replace("\n", "\\n")
                + "\\n-----END PUBLIC KEY-----";

        RsaKeyProvider reloaded = new RsaKeyProvider(privatePem, publicPem, "kule-prod-2026");
        assertThat(reloaded.getKeyId()).isEqualTo("kule-prod-2026");
        assertThat(reloaded.getPublicKey()).isEqualTo(source.getPublicKey());
        assertThat(reloaded.getPrivateKey()).isEqualTo(source.getPrivateKey());
    }

    @Test
    void signAndVerifyRs256RoundTripPreservesAllClaims() {
        RsaKeyProvider keyProvider = new RsaKeyProvider();
        JwtTokenProvider signer = new JwtTokenProvider(keyProvider, Duration.ofMinutes(15));

        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();

        TokenClaims input = new TokenClaims(
                userId,
                "alice@kuleana.test",
                orgId,
                true,
                false,
                Set.of(PlatformRole.ORG_ADMIN, PlatformRole.APP_USER),
                Map.of(SubApp.ACCESS, AccessTier.ORG_ADMIN, SubApp.TRACKER, AccessTier.MANAGER),
                List.of(new AssetGrant("tracker", "project", projectId, AccessLevel.APPROVE))
        );

        String token = signer.generateToken(input);
        VerifiedTokenClaims verified = signer.verify(token);

        assertThat(verified.userId()).isEqualTo(userId);
        assertThat(verified.username()).isEqualTo("alice@kuleana.test");
        assertThat(verified.activeOrgId()).isEqualTo(orgId);
        assertThat(verified.actAs()).isTrue();
        assertThat(verified.superAdmin()).isFalse();
        assertThat(verified.platformRoles()).containsExactlyInAnyOrder(PlatformRole.ORG_ADMIN, PlatformRole.APP_USER);
        assertThat(verified.apps()).containsEntry(SubApp.ACCESS, AccessTier.ORG_ADMIN)
                .containsEntry(SubApp.TRACKER, AccessTier.MANAGER);
        assertThat(verified.assetGrants()).containsExactly(
                new AssetGrant("tracker", "project", projectId, AccessLevel.APPROVE));
        assertThat(verified.jti()).isNotBlank();
        assertThat(verified.keyId()).isEqualTo(keyProvider.getKeyId());
        assertThat(verified.issuedAt()).isNotNull();
        assertThat(verified.expiresAt()).isAfter(verified.issuedAt());
    }

    @Test
    void rejectsExpiredTamperedWrongKidWrongIssuerWrongAudienceAndHs256() {
        RsaKeyProvider keyProvider = new RsaKeyProvider();
        JwtTokenProvider signer = new JwtTokenProvider(keyProvider, Duration.ofMinutes(15));
        JwksJwtVerifier verifier = new JwksJwtVerifier(keyProvider.getKeyId(), keyProvider.getPublicKey());

        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        TokenClaims claims = new TokenClaims(
                userId, "bob", orgId, false, false,
                Set.of(PlatformRole.APP_USER), Map.of(SubApp.TRACKER, AccessTier.VIEWER), List.of()
        );

        // Expired
        String expired = signer.generateToken(claims,
                Instant.now().minus(Duration.ofMinutes(20)),
                Instant.now().minus(Duration.ofMinutes(5)),
                UUID.randomUUID().toString());
        assertThat(verifier.isValid(expired)).isFalse();

        // Tampered
        String valid = signer.generateToken(claims);
        String tampered = valid.substring(0, valid.length() - 5) + "XXXXX";
        assertThat(verifier.isValid(tampered)).isFalse();

        // Unknown kid
        JwksJwtVerifier otherKidVerifier = new JwksJwtVerifier("different-kid", keyProvider.getPublicKey());
        assertThatThrownBy(() -> otherKidVerifier.verify(valid))
                .isInstanceOf(JwtException.class)
                .hasMessageContaining("kid");

        // Wrong issuer
        String wrongIss = Jwts.builder()
                .setHeaderParam("kid", keyProvider.getKeyId())
                .setIssuer("evil-issuer")
                .setAudience(JwtTokenProvider.AUDIENCE)
                .setSubject(userId.toString())
                .claim("username", "bob")
                .claim("activeOrg", orgId.toString())
                .setIssuedAt(new Date())
                .setExpiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(keyProvider.getPrivateKey(), SignatureAlgorithm.RS256)
                .compact();
        assertThat(verifier.isValid(wrongIss)).isFalse();

        // Wrong audience
        String wrongAud = Jwts.builder()
                .setHeaderParam("kid", keyProvider.getKeyId())
                .setIssuer(JwtTokenProvider.ISSUER)
                .setAudience("other-api")
                .setSubject(userId.toString())
                .claim("username", "bob")
                .claim("activeOrg", orgId.toString())
                .setIssuedAt(new Date())
                .setExpiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(keyProvider.getPrivateKey(), SignatureAlgorithm.RS256)
                .compact();
        assertThat(verifier.isValid(wrongAud)).isFalse();

        // HS256 algorithm confusion
        String hs256 = Jwts.builder()
                .setHeaderParam("kid", keyProvider.getKeyId())
                .setIssuer(JwtTokenProvider.ISSUER)
                .setAudience(JwtTokenProvider.AUDIENCE)
                .setSubject(userId.toString())
                .claim("username", "bob")
                .claim("activeOrg", orgId.toString())
                .setIssuedAt(new Date())
                .setExpiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(Keys.hmacShaKeyFor("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)),
                        SignatureAlgorithm.HS256)
                .compact();
        assertThatThrownBy(() -> verifier.verify(hs256))
                .isInstanceOf(JwtException.class)
                .hasMessageContaining("RS256");
    }

    @Test
    void nonSuperAdminCannotOmitActiveOrg() {
        assertThatThrownBy(() -> new TokenClaims(
                UUID.randomUUID(), "alice", null, false, false,
                Set.of(PlatformRole.APP_USER), Map.of(), List.of()
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("activeOrgId");

        // Allowed for Super Admin platform mode
        TokenClaims saPlatform = new TokenClaims(
                UUID.randomUUID(), "super", null, false, true,
                Set.of(PlatformRole.KULE_SUPER_ADMIN), Map.of(), List.of()
        );
        assertThat(saPlatform.activeOrgId()).isNull();
    }

    @Test
    void remoteJwksVerifierCachesKeysAndRefreshesOnRotation() throws Exception {
        RsaKeyProvider key1 = new RsaKeyProvider((String) null, (String) null, "kid-1");
        RsaKeyProvider key2 = new RsaKeyProvider((String) null, (String) null, "kid-2");

        AtomicInteger hits = new AtomicInteger();
        RsaKeyProvider[] active = {key1};

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/.well-known/jwks.json", exchange -> {
            hits.incrementAndGet();
            byte[] json = toJwkSetJson(active[0].getJwkSet()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            exchange.getResponseBody().write(json);
            exchange.close();
        });
        server.start();
        try {
            URI jwksUri = URI.create("http://localhost:" + server.getAddress().getPort() + "/.well-known/jwks.json");
            JwksJwtVerifier verifier = new JwksJwtVerifier(jwksUri, Duration.ofMinutes(10), Duration.ZERO, null);

            TokenClaims claims = new TokenClaims(
                    UUID.randomUUID(), "carol", UUID.randomUUID(), false, false,
                    Set.of(PlatformRole.APP_USER), Map.of(SubApp.TRACKER, AccessTier.OPERATOR), List.of()
            );

            String token1 = new JwtTokenProvider(key1, Duration.ofMinutes(5)).generateToken(claims);
            assertThat(verifier.verify(token1).keyId()).isEqualTo("kid-1");
            assertThat(verifier.verify(token1).username()).isEqualTo("carol");
            assertThat(hits.get()).isEqualTo(1); // cached!

            // Rotate key on server
            active[0] = key2;
            String token2 = new JwtTokenProvider(key2, Duration.ofMinutes(5)).generateToken(claims);
            assertThat(verifier.verify(token2).keyId()).isEqualTo("kid-2");
            assertThat(hits.get()).isEqualTo(2); // refreshed once on unknown kid!

            // With 30s cooldown, rapid unknown-kid requests do NOT amplify outbound JWKS calls (S1)
            JwksJwtVerifier throttled = new JwksJwtVerifier(jwksUri, Duration.ofMinutes(10));
            assertThat(throttled.verify(token2).keyId()).isEqualTo("kid-2");
            int hitsBeforeFlood = hits.get();
            String token1Again = new JwtTokenProvider(key1, Duration.ofMinutes(5)).generateToken(claims);
            assertThat(throttled.isValid(token1Again)).isFalse();
            assertThat(throttled.isValid(token1Again)).isFalse();
            assertThat(hits.get()).isEqualTo(hitsBeforeFlood);
        } finally {
            server.stop(0);
        }
    }
}
