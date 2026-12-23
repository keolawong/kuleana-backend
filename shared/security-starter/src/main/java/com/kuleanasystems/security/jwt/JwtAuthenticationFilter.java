package com.kuleanasystems.security.jwt;

import com.kuleanasystems.security.TokenRevocationChecker;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.model.PlatformRole;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Verifies RS256 JWTs from {@code Authorization: Bearer <token>} (or {@code jwt} HttpOnly cookie),
 * checks {@link TokenRevocationChecker}, and sets the Spring {@code SecurityContext} with
 * canonical {@code ROLE_*} authorities and an {@link OrgContext} attached to {@code auth.details}.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwksJwtVerifier jwtVerifier;
    private final TokenRevocationChecker revocationChecker;

    public JwtAuthenticationFilter(JwksJwtVerifier jwtVerifier, TokenRevocationChecker revocationChecker) {
        if (jwtVerifier == null) {
            throw new IllegalArgumentException("jwtVerifier must not be null");
        }
        this.jwtVerifier = jwtVerifier;
        this.revocationChecker = revocationChecker;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            // Do not overwrite an already-authenticated context (e.g. InternalServiceAuthFilter)
            if (SecurityContextHolder.getContext().getAuthentication() == null) {
                String token = extractToken(request);
                if (StringUtils.hasText(token)) {
                    Optional<VerifiedTokenClaims> verifiedOpt = jwtVerifier.tryVerify(token);
                    if (verifiedOpt.isPresent()) {
                        VerifiedTokenClaims claims = verifiedOpt.get();
                        boolean revoked = revocationChecker != null
                                && revocationChecker.isRevoked(claims.userId(), claims.jti(), claims.issuedAt());

                        if (revoked) {
                            log.debug("Rejected revoked JWT jti={} userId={}", claims.jti(), claims.userId());
                        } else {
                            OrgContext orgContext = claims.toOrgContext();
                            List<SimpleGrantedAuthority> authorities = buildAuthorities(claims);

                            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                                    claims.username(),
                                    null,
                                    authorities
                            );
                            auth.setDetails(orgContext);
                            SecurityContextHolder.getContext().setAuthentication(auth);
                        }
                    }
                }
            }
        } catch (Exception ex) {
            log.debug("Could not authenticate JWT request: {}", ex.getMessage());
        }

        filterChain.doFilter(request, response);
    }

    private List<SimpleGrantedAuthority> buildAuthorities(VerifiedTokenClaims claims) {
        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        for (PlatformRole role : claims.platformRoles()) {
            authorities.add(new SimpleGrantedAuthority(role.asAuthority()));
        }
        if (claims.superAdmin()) {
            SimpleGrantedAuthority sa = new SimpleGrantedAuthority(PlatformRole.KULE_SUPER_ADMIN.asAuthority());
            if (!authorities.contains(sa)) {
                authorities.add(sa);
            }
        }
        claims.apps().forEach((app, tier) ->
                authorities.add(new SimpleGrantedAuthority("APP_" + app.name() + "_" + tier.name()))
        );
        return authorities;
    }

    private String extractToken(HttpServletRequest request) {
        String bearer = request.getHeader("Authorization");
        if (StringUtils.hasText(bearer) && bearer.startsWith("Bearer ")) {
            return bearer.substring(7).trim();
        }
        // S3: Never accept cookie-borne JWTs as bearer credentials while CSRF is disabled
        return null;
    }
}
