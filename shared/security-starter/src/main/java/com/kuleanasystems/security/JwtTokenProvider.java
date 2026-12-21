package com.kuleanasystems.security;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

@Component
public class JwtTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenProvider.class);
    private static final int MIN_SECRET_BYTES = 32;

    @Value("${app.jwtSecret}")
    private String jwtSecret;

    @Value("${app.jwtExpirationMs:86400000}")
    private int jwtExpirationMs;

    private Key key;

    @PostConstruct
    public void init() {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException("app.jwtSecret must be configured and non-blank");
        }
        byte[] keyBytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "app.jwtSecret must be at least " + MIN_SECRET_BYTES + " bytes (256 bits) long");
        }
        this.key = Keys.hmacShaKeyFor(keyBytes);
    }

    public String generateToken(Authentication authentication) {
        return generateToken(authentication, (String) null);
    }

    public String generateToken(Authentication authentication, String activeOrgId) {
        String username = authentication.getName();
        String roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.joining(","));

        return generateToken(username, roles, activeOrgId);
    }

    public String generateToken(String username, String roles) {
        return generateToken(username, roles, (String) null);
    }

    public String generateToken(String username, String roles, String activeOrgId) {
        return generateToken(username, roles, activeOrgId, (String) null);
    }

    public String generateToken(String username, String roles, String activeOrgId, String orgIds) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + jwtExpirationMs);

        JwtBuilder builder = Jwts.builder()
                .setSubject(username)
                .claim("roles", roles != null ? roles : "")
                .setIssuedAt(now)
                .setExpiration(expiryDate);

        if (activeOrgId != null && !activeOrgId.trim().isEmpty()) {
            builder.claim("activeOrgId", activeOrgId.trim());
            builder.claim("orgId", activeOrgId.trim());
        }

        if (orgIds != null && !orgIds.trim().isEmpty()) {
            builder.claim("orgIds", orgIds.trim());
        }

        return builder.signWith(key, SignatureAlgorithm.HS256).compact();
    }

    public List<String> getOrgIdsFromJwtToken(String token) {
        Claims claims = getClaimsFromJwtToken(token);
        String orgIds = claims.get("orgIds", String.class);
        if (orgIds != null && !orgIds.trim().isEmpty()) {
            return java.util.Arrays.stream(orgIds.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toList());
        }
        return java.util.Collections.emptyList();
    }

    public String getUsernameFromJwtToken(String token) {
        return getClaimsFromJwtToken(token).getSubject();
    }

    public String getRolesFromJwtToken(String token) {
        return getClaimsFromJwtToken(token).get("roles", String.class);
    }

    public String getActiveOrgIdFromJwtToken(String token) {
        Claims claims = getClaimsFromJwtToken(token);
        String orgId = claims.get("activeOrgId", String.class);
        if (orgId == null) {
            orgId = claims.get("orgId", String.class);
        }
        return orgId;
    }

    public Claims getClaimsFromJwtToken(String token) {
        return Jwts.parserBuilder().setSigningKey(key).build()
                .parseClaimsJws(token).getBody();
    }

    public boolean validateJwtToken(String authToken) {
        try {
            Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(authToken);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Invalid JWT token: {}", e.getMessage());
        }
        return false;
    }
}
