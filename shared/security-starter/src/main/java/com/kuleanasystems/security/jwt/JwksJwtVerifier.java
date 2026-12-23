package com.kuleanasystems.security.jwt;

import com.kuleanasystems.security.model.AccessLevel;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.AssetGrant;
import com.kuleanasystems.security.model.PlatformRole;
import com.kuleanasystems.security.model.SubApp;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.SigningKeyResolverAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Key;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies Kuleana RS256 access JWTs against either a remote JWKS URI (with in-memory TTL cache)
 * or a local {@link RSAPublicKey} (for {@code auth-service} and unit tests).
 *
 * <p>Enforces algorithm {@code RS256}, {@code iss = "kuleana-auth"}, {@code aud = "kuleana-api"},
 * {@code exp}, and {@code kid}.</p>
 */
public class JwksJwtVerifier {

    private static final Logger log = LoggerFactory.getLogger(JwksJwtVerifier.class);
    private static final Pattern JWK_OBJECT_PATTERN = Pattern.compile("\\{[^{}]*\\}");
    private static final Duration DEFAULT_CACHE_TTL = Duration.ofMinutes(15);
    private static final Duration MIN_REFRESH_INTERVAL = Duration.ofSeconds(30);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private final URI jwksUri;
    private final Duration cacheTtl;
    private final Duration minRefreshInterval;
    private final HttpClient httpClient;
    private final Map<String, RSAPublicKey> staticKeys;
    private final AtomicReference<CachedKeySet> cacheRef = new AtomicReference<>();
    private final AtomicReference<Instant> lastRefreshAttemptRef = new AtomicReference<>(Instant.EPOCH);

    private record CachedKeySet(Map<String, RSAPublicKey> keys, Instant expiresAt) {
        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    /**
     * Local verification constructor using a single known RSA public key and key ID.
     */
    public JwksJwtVerifier(String keyId, RSAPublicKey publicKey) {
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalArgumentException("keyId must not be null or blank");
        }
        if (publicKey == null) {
            throw new IllegalArgumentException("publicKey must not be null");
        }
        this.jwksUri = null;
        this.cacheTtl = DEFAULT_CACHE_TTL;
        this.minRefreshInterval = MIN_REFRESH_INTERVAL;
        this.httpClient = null;
        this.staticKeys = Map.of(keyId.trim(), publicKey);
    }

    /**
     * Remote JWKS verification constructor with configurable cache TTL.
     */
    public JwksJwtVerifier(URI jwksUri, Duration cacheTtl) {
        this(jwksUri, cacheTtl, MIN_REFRESH_INTERVAL, HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build());
    }

    public JwksJwtVerifier(URI jwksUri, Duration cacheTtl, HttpClient httpClient) {
        this(jwksUri, cacheTtl, MIN_REFRESH_INTERVAL, httpClient);
    }

    public JwksJwtVerifier(URI jwksUri, Duration cacheTtl, Duration minRefreshInterval, HttpClient httpClient) {
        if (jwksUri == null) {
            throw new IllegalArgumentException("jwksUri must not be null");
        }
        this.jwksUri = jwksUri;
        this.cacheTtl = (cacheTtl != null && !cacheTtl.isNegative() && !cacheTtl.isZero())
                ? cacheTtl
                : DEFAULT_CACHE_TTL;
        this.minRefreshInterval = (minRefreshInterval != null && !minRefreshInterval.isNegative())
                ? minRefreshInterval
                : MIN_REFRESH_INTERVAL;
        this.httpClient = (httpClient != null)
                ? httpClient
                : HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
        this.staticKeys = null;
    }

    /**
     * Verifies and parses a compact RS256 JWT into {@link VerifiedTokenClaims}.
     *
     * @throws JwtException if signature, algorithm, {@code iss}, {@code aud}, {@code exp}, {@code kid},
     *                      or required claims are invalid.
     */
    public VerifiedTokenClaims verify(String token) {
        if (token == null || token.isBlank()) {
            throw new JwtException("JWT token must not be null or blank");
        }

        final String[] resolvedKid = new String[1];
        SigningKeyResolverAdapter resolver = new SigningKeyResolverAdapter() {
            @Override
            public Key resolveSigningKey(JwsHeader header, Claims claims) {
                String alg = header.getAlgorithm();
                if (!SignatureAlgorithm.RS256.getValue().equals(alg)) {
                    throw new JwtException("Unsupported JWT algorithm: " + alg + " (expected RS256)");
                }
                String kid = header.getKeyId();
                if (kid == null || kid.isBlank()) {
                    throw new JwtException("Missing required JWT header 'kid'");
                }
                resolvedKid[0] = kid;
                return resolvePublicKey(kid);
            }
        };

        Jws<Claims> jws = Jwts.parserBuilder()
                .requireIssuer(JwtTokenProvider.ISSUER)
                .requireAudience(JwtTokenProvider.AUDIENCE)
                .setSigningKeyResolver(resolver)
                .build()
                .parseClaimsJws(token);

        Claims claims = jws.getBody();
        return parseVerifiedClaims(claims, resolvedKid[0]);
    }

    public Optional<VerifiedTokenClaims> tryVerify(String token) {
        try {
            return Optional.of(verify(token));
        } catch (JwtException | IllegalArgumentException ex) {
            log.debug("JWT verification failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public boolean isValid(String token) {
        return tryVerify(token).isPresent();
    }

    /**
     * Forces a fresh fetch of remote JWKS keys. No-op in static local-key mode.
     */
    public synchronized Map<String, RSAPublicKey> refreshJwks() {
        if (staticKeys != null) {
            return staticKeys;
        }
        try {
            HttpRequest req = HttpRequest.newBuilder(jwksUri)
                    .GET()
                    .timeout(HTTP_TIMEOUT)
                    .header("Accept", "application/json")
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new JwtException("Failed to fetch JWKS from " + jwksUri + ": HTTP " + resp.statusCode());
            }
            Map<String, RSAPublicKey> parsed = parseJwkSetJson(resp.body());
            Instant now = Instant.now();
            lastRefreshAttemptRef.set(now);
            cacheRef.set(new CachedKeySet(parsed, now.plus(cacheTtl)));
            return parsed;
        } catch (JwtException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new JwtException("Error fetching JWKS from " + jwksUri + ": " + ex.getMessage(), ex);
        }
    }

    private RSAPublicKey resolvePublicKey(String kid) {
        if (staticKeys != null) {
            RSAPublicKey key = staticKeys.get(kid);
            if (key == null) {
                throw new JwtException("Unknown JWT key ID (kid): " + kid);
            }
            return key;
        }

        CachedKeySet cached = cacheRef.get();
        if (cached == null || cached.isExpired()) {
            Map<String, RSAPublicKey> refreshed = refreshJwks();
            RSAPublicKey key = refreshed.get(kid);
            if (key == null) {
                throw new JwtException("Unknown JWT key ID (kid): " + kid);
            }
            return key;
        }

        RSAPublicKey key = cached.keys().get(kid);
        if (key != null) {
            return key;
        }

        // Key rotation support with rate-limited refresh (prevents bogus-kid DoS amplification)
        Instant now = Instant.now();
        Instant lastAttempt = lastRefreshAttemptRef.get();
        if (now.isBefore(lastAttempt.plus(minRefreshInterval))) {
            throw new JwtException("Unknown JWT key ID (kid) and JWKS refresh cooldown active: " + kid);
        }
        lastRefreshAttemptRef.set(now);
        Map<String, RSAPublicKey> refreshed = refreshJwks();
        key = refreshed.get(kid);
        if (key == null) {
            throw new JwtException("Unknown JWT key ID (kid) after JWKS refresh: " + kid);
        }
        return key;
    }

    private Map<String, RSAPublicKey> parseJwkSetJson(String json) throws Exception {
        if (json == null || !json.contains("\"keys\"")) {
            throw new JwtException("Invalid JWKS payload: missing 'keys' array");
        }
        int keysIdx = json.indexOf("\"keys\"");
        int arrStart = json.indexOf('[', keysIdx);
        int arrEnd = json.indexOf(']', arrStart);
        if (arrStart < 0 || arrEnd < 0) {
            throw new JwtException("Invalid JWKS payload: malformed 'keys' array");
        }
        String keysArray = json.substring(arrStart, arrEnd + 1);
        Map<String, RSAPublicKey> result = new HashMap<>();
        KeyFactory kf = KeyFactory.getInstance("RSA");
        Matcher objMatcher = JWK_OBJECT_PATTERN.matcher(keysArray);
        while (objMatcher.find()) {
            String obj = objMatcher.group();
            String kty = extractJsonString(obj, "kty");
            String kid = extractJsonString(obj, "kid");
            String n = extractJsonString(obj, "n");
            String e = extractJsonString(obj, "e");
            if (!"RSA".equals(kty) || kid == null || n == null || e == null) {
                continue;
            }
            BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(n));
            BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(e));
            RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new RSAPublicKeySpec(modulus, exponent));
            result.put(kid, pub);
        }
        if (result.isEmpty()) {
            throw new JwtException("JWKS payload contained no usable RSA keys");
        }
        return Collections.unmodifiableMap(result);
    }

    private static String extractJsonString(String jsonObject, String field) {
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*\"([^\"]+)\"");
        Matcher matcher = pattern.matcher(jsonObject);
        return matcher.find() ? matcher.group(1) : null;
    }

    @SuppressWarnings("unchecked")
    private VerifiedTokenClaims parseVerifiedClaims(Claims claims, String kid) {
        UUID userId;
        try {
            userId = UUID.fromString(claims.getSubject());
        } catch (Exception ex) {
            throw new JwtException("JWT 'sub' must be a valid user UUID", ex);
        }

        String username = claims.get(JwtTokenProvider.CLAIM_USERNAME, String.class);
        if (username == null || username.isBlank()) {
            throw new JwtException("JWT missing required 'username' claim");
        }

        String activeOrgRaw = claims.get(JwtTokenProvider.CLAIM_ACTIVE_ORG, String.class);
        UUID activeOrgId = null;
        if (activeOrgRaw != null && !activeOrgRaw.isBlank()) {
            try {
                activeOrgId = UUID.fromString(activeOrgRaw.trim());
            } catch (IllegalArgumentException ex) {
                throw new JwtException("JWT 'activeOrg' claim must be a valid UUID", ex);
            }
        }

        boolean actAs = Boolean.TRUE.equals(claims.get(JwtTokenProvider.CLAIM_ACT_AS, Boolean.class));
        boolean superAdmin = Boolean.TRUE.equals(claims.get(JwtTokenProvider.CLAIM_SUPER_ADMIN, Boolean.class));

        if (!superAdmin && activeOrgId == null) {
            throw new JwtException("JWT 'activeOrg' is required for non-superAdmin tokens");
        }

        Set<PlatformRole> platformRoles = EnumSet.noneOf(PlatformRole.class);
        Object rawRoles = claims.get(JwtTokenProvider.CLAIM_PLATFORM_ROLES);
        if (rawRoles instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    platformRoles.add(PlatformRole.fromString(item.toString()));
                }
            }
        }
        if (superAdmin) {
            platformRoles.add(PlatformRole.KULE_SUPER_ADMIN);
        }

        Map<SubApp, AccessTier> apps = new EnumMap<>(SubApp.class);
        Object rawApps = claims.get(JwtTokenProvider.CLAIM_APPS);
        if (rawApps instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    SubApp app = SubApp.findByCode(entry.getKey().toString()).orElse(null);
                    if (app != null) {
                        apps.put(app, AccessTier.fromString(entry.getValue().toString()));
                    }
                }
            }
        }

        List<AssetGrant> grants = new ArrayList<>();
        Object rawGrants = claims.get(JwtTokenProvider.CLAIM_ASSET_GRANTS);
        if (rawGrants instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, Object> gm = (Map<String, Object>) m;
                    String app = gm.get("app") != null ? gm.get("app").toString() : null;
                    String resourceType = gm.get("resourceType") != null ? gm.get("resourceType").toString() : null;
                    UUID resourceId = null;
                    if (gm.get("resourceId") != null && !gm.get("resourceId").toString().isBlank()) {
                        resourceId = UUID.fromString(gm.get("resourceId").toString().trim());
                    }
                    AccessLevel level = gm.get("level") != null
                            ? AccessLevel.fromString(gm.get("level").toString())
                            : AccessLevel.NONE;
                    grants.add(new AssetGrant(app, resourceType, resourceId, level));
                }
            }
        }

        Instant issuedAt = claims.getIssuedAt() != null ? claims.getIssuedAt().toInstant() : null;
        Instant expiresAt = claims.getExpiration() != null ? claims.getExpiration().toInstant() : null;
        String jti = claims.getId();

        return new VerifiedTokenClaims(
                userId,
                username,
                activeOrgId,
                actAs,
                superAdmin,
                platformRoles,
                apps,
                grants,
                issuedAt,
                expiresAt,
                jti,
                kid
        );
    }
}
