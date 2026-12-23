package com.kuleanasystems.security.jwt;

import com.kuleanasystems.security.model.AssetGrant;
import com.kuleanasystems.security.model.PlatformRole;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * RS256 JWT issuer (for {@code auth-service}) and local verification convenience wrapper.
 *
 * <p>Always signs with {@code iss = "kuleana-auth"}, {@code aud = "kuleana-api"}, and the
 * configured RSA keypair's {@code kid} header.</p>
 */
public class JwtTokenProvider {

    public static final String ISSUER = "kuleana-auth";
    public static final String AUDIENCE = "kuleana-api";

    public static final String CLAIM_USERNAME = "username";
    public static final String CLAIM_ACTIVE_ORG = "activeOrg";
    public static final String CLAIM_ACT_AS = "actAs";
    public static final String CLAIM_SUPER_ADMIN = "superAdmin";
    public static final String CLAIM_PLATFORM_ROLES = "platformRoles";
    public static final String CLAIM_APPS = "apps";
    public static final String CLAIM_ASSET_GRANTS = "assetGrants";

    private final RsaKeyProvider keyProvider;
    private final Duration accessTokenTtl;
    private final JwksJwtVerifier localVerifier;

    public JwtTokenProvider(RsaKeyProvider keyProvider, Duration accessTokenTtl) {
        if (keyProvider == null) {
            throw new IllegalArgumentException("keyProvider must not be null");
        }
        if (accessTokenTtl == null) {
            throw new IllegalArgumentException("accessTokenTtl must not be null");
        }
        this.keyProvider = keyProvider;
        this.accessTokenTtl = accessTokenTtl;
        this.localVerifier = new JwksJwtVerifier(keyProvider.getKeyId(), keyProvider.getPublicKey());
    }

    public String generateToken(TokenClaims claims) {
        Instant now = Instant.now();
        return generateToken(claims, now, now.plus(accessTokenTtl), UUID.randomUUID().toString());
    }

    public String generateToken(TokenClaims claims, Instant issuedAt, Instant expiresAt, String jti) {
        if (claims == null) {
            throw new IllegalArgumentException("claims must not be null");
        }
        if (jti == null || jti.isBlank()) {
            throw new IllegalArgumentException("jti must not be null or blank");
        }

        List<String> roleNames = claims.platformRoles().stream()
                .map(PlatformRole::name)
                .toList();

        Map<String, String> appMap = new LinkedHashMap<>();
        claims.apps().forEach((app, tier) -> {
            if (app != null && tier != null) {
                appMap.put(app.getCode(), tier.name());
            }
        });

        List<Map<String, Object>> grantList = claims.assetGrants().stream()
                .map(JwtTokenProvider::toCompactGrantMap)
                .toList();

        var builder = Jwts.builder()
                .setHeaderParam("kid", keyProvider.getKeyId())
                .setIssuer(ISSUER)
                .setAudience(AUDIENCE)
                .setSubject(claims.userId().toString())
                .setId(jti)
                .setIssuedAt(Date.from(issuedAt))
                .setExpiration(Date.from(expiresAt))
                .claim(CLAIM_USERNAME, claims.username())
                .claim(CLAIM_ACT_AS, claims.actAs())
                .claim(CLAIM_SUPER_ADMIN, claims.superAdmin())
                .claim(CLAIM_PLATFORM_ROLES, roleNames)
                .claim(CLAIM_APPS, appMap)
                .claim(CLAIM_ASSET_GRANTS, grantList);

        if (claims.activeOrgId() != null) {
            builder.claim(CLAIM_ACTIVE_ORG, claims.activeOrgId().toString());
        } else {
            builder.claim(CLAIM_ACTIVE_ORG, null);
        }

        return builder.signWith(keyProvider.getPrivateKey(), SignatureAlgorithm.RS256).compact();
    }

    public VerifiedTokenClaims verify(String token) {
        return localVerifier.verify(token);
    }

    public Optional<VerifiedTokenClaims> tryVerify(String token) {
        return localVerifier.tryVerify(token);
    }

    public boolean validate(String token) {
        return localVerifier.isValid(token);
    }

    public RsaKeyProvider getKeyProvider() {
        return keyProvider;
    }

    public Duration getAccessTokenTtl() {
        return accessTokenTtl;
    }

    private static Map<String, Object> toCompactGrantMap(AssetGrant grant) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("app", grant.app());
        map.put("resourceType", grant.resourceType());
        map.put("resourceId", grant.resourceId() != null ? grant.resourceId().toString() : null);
        map.put("level", grant.level().name());
        return map;
    }
}
