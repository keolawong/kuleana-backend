package com.kuleanasystems.auth.service;

import com.kuleanasystems.auth.dto.AuthDtos;
import com.kuleanasystems.auth.entity.AccessGroup;
import com.kuleanasystems.auth.entity.Organization;
import com.kuleanasystems.auth.entity.RefreshToken;
import com.kuleanasystems.auth.entity.User;
import com.kuleanasystems.auth.entity.UserAccessGroup;
import com.kuleanasystems.auth.repository.AccessGroupRepository;
import com.kuleanasystems.auth.repository.OrganizationRepository;
import com.kuleanasystems.auth.repository.RefreshTokenRepository;
import com.kuleanasystems.auth.repository.UserAccessGroupRepository;
import com.kuleanasystems.auth.repository.UserRepository;
import com.kuleanasystems.auth.tracker.AuthTrackerEmitter;
import com.kuleanasystems.security.context.OrgContext;
import com.kuleanasystems.security.jwt.JwtTokenProvider;
import com.kuleanasystems.security.jwt.TokenClaims;
import com.kuleanasystems.security.model.PlatformRole;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Handles authentication, RS256 access token minting, refresh-token rotation,
 * safe org-switching with {@code actAs} audit trail, and platform scope entry.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    public static final String REFRESH_COOKIE_NAME = "kule_refresh";
    private static final String DENIED_ORG_MSG = "Access denied to requested organization.";
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final Duration LOCKOUT_DURATION = Duration.ofMinutes(15);
    // Pre-computed BCrypt dummy hash for constant-time timing parity on unknown usernames (S8)
    private static final String DUMMY_BCRYPT_HASH =
            "$2a$10$7EqJtq98hPqEX7fNZaFWoOhi5P8sS6r7e6M8k7p6m4xR2b3c4d5e6";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final AccessGroupRepository accessGroupRepository;
    private final UserAccessGroupRepository userAccessGroupRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final EffectiveAccessService effectiveAccessService;
    private final CaptchaVerificationService captchaVerificationService;
    private final AuditLogService auditLogService;
    private final AuthTrackerEmitter trackerEmitter;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;

    @Value("${security.captcha.turnstile.enabled:true}")
    private boolean captchaEnabled = true;

    @Value("${security.captcha.turnstile.site-key:1x00000000000000000000AA}")
    private String turnstileSiteKey = "1x00000000000000000000AA";

    @Value("${security.jwt.refresh-token-ttl-days:7}")
    private long refreshTokenTtlDays = 7;

    @Value("${security.jwt.act-as-ttl-minutes:60}")
    private long actAsTtlMinutes = 60;

    @Value("${security.cookie.secure:true}")
    private boolean cookieSecure = true;

    @Transactional(readOnly = true)
    public AuthDtos.RegistrationConfigResponse getRegistrationConfig(String appName, String orgSlug) {
        Organization org = resolveRegistrationOrg(orgSlug);
        String resolvedApp = (appName != null && !appName.isBlank()) ? appName.trim().toLowerCase() : "admin";
        String displayTitle = switch (resolvedApp) {
            case "tracker" -> "Kuleana Tracker";
            case "assets" -> "Kuleana Assets";
            case "intake" -> "Kuleana Intake";
            case "ringside" -> "Ringside";
            default -> "Kuleana Admin";
        };
        return new AuthDtos.RegistrationConfigResponse(
                resolvedApp,
                displayTitle,
                org != null ? org.getSlug() : null,
                org != null ? org.getName() : null,
                captchaEnabled,
                turnstileSiteKey
        );
    }

    @Transactional
    public AuthDtos.RegisterResponse register(AuthDtos.RegisterRequest request, HttpServletRequest httpReq) {
        String remoteIp = httpReq != null ? httpReq.getRemoteAddr() : null;
        if (!captchaVerificationService.verifyCaptcha(request.captchaToken(), remoteIp)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Security verification challenge failed.");
        }

        String username = request.username().trim();
        String firstName = request.firstName().trim();
        String lastName = request.lastName().trim();

        if (userRepository.findByUsernameIgnoreCase(username).isPresent()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "An account with username '" + username + "' already exists."
            );
        }

        try {
            PasswordValidator.validate(request.password(), username, firstName, lastName);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        }

        String displayName = (firstName + " " + lastName).trim();
        User user = User.builder()
                .username(username)
                .passwordHash(passwordEncoder.encode(request.password()))
                .firstName(firstName)
                .lastName(lastName)
                .displayName(displayName.isEmpty() ? username : displayName)
                .status("ACTIVE")
                .tokensValidAfter(OffsetDateTime.now(ZoneOffset.UTC))
                .forcePasswordChange(false)
                .failedLoginAttempts(0)
                .lockoutRound(0)
                .build();
        user = userRepository.save(user);

        Organization org = resolveRegistrationOrg(request.organizationSlug());
        UUID orgId = org != null ? org.getId() : null;
        List<UUID> initialGroupIds = new ArrayList<>();
        if (org != null) {
            UUID finalUserId = user.getId();
            Optional<AccessGroup> defaultGroup = accessGroupRepository.findByOrgIdAndSlugIgnoreCase(org.getId(), "members")
                    .or(() -> accessGroupRepository.findByOrgIdAndSlugIgnoreCase(org.getId(), "viewers"))
                    .or(() -> accessGroupRepository.findByOrgIdAndSlugIgnoreCase(org.getId(), "users"));
            defaultGroup.filter(g -> Boolean.TRUE.equals(g.getIsActive())).ifPresent(g -> {
                userAccessGroupRepository.save(UserAccessGroup.builder()
                        .userId(finalUserId)
                        .groupId(g.getId())
                        .assignedBy(finalUserId)
                        .build());
                initialGroupIds.add(g.getId());
            });
        }

        auditLogService.record(
                user.getId(), user.getUsername(), "REGISTER",
                null, orgId, "USER", user.getId(),
                false, null, null, null, httpReq
        );
        trackerEmitter.emitUserCreated(orgId, user.getId(), user.getId(), false, initialGroupIds, "SELF_REGISTER");
        if (orgId != null && !initialGroupIds.isEmpty()) {
            trackerEmitter.emitUserAccessProvisioned(orgId, user.getId(), user.getId(), initialGroupIds, "SELF_REGISTER");
        }

        return new AuthDtos.RegisterResponse(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getStatus(),
                orgId,
                "Registration successful! Please login."
        );
    }

    private Organization resolveRegistrationOrg(String orgSlug) {
        if (orgSlug != null && !orgSlug.isBlank()) {
            return organizationRepository.findBySlugIgnoreCase(orgSlug.trim()).orElse(null);
        }
        return organizationRepository.findFirstByIsDefaultTrue().orElse(null);
    }

    @Transactional
    public AuthDtos.SessionResponse login(
            AuthDtos.LoginRequest request,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        User user = userRepository.findByUsernameIgnoreCase(request.username().trim()).orElse(null);
        if (user == null) {
            // S8: Run dummy BCrypt verification so unknown usernames match timing of wrong passwords
            passwordEncoder.matches(request.password(), DUMMY_BCRYPT_HASH);
            trackerEmitter.emitLoginFailed(null, null, "INVALID_CREDENTIALS");
            throw new BadCredentialsException("Invalid username or password.");
        }

        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            passwordEncoder.matches(request.password(), DUMMY_BCRYPT_HASH);
            trackerEmitter.emitLoginFailed(null, user.getId(), "ACCOUNT_INACTIVE");
            throw new BadCredentialsException("Invalid username or password.");
        }
        if (user.getAccountLockedUntil() != null && user.getAccountLockedUntil().isAfter(OffsetDateTime.now())) {
            trackerEmitter.emitLoginFailed(null, user.getId(), "ACCOUNT_LOCKED");
            throw new ResponseStatusException(HttpStatus.LOCKED, "Account is temporarily locked. Try again later.");
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            int attempts = (user.getFailedLoginAttempts() != null ? user.getFailedLoginAttempts() : 0) + 1;
            user.setFailedLoginAttempts(attempts);
            boolean newlyLocked = false;
            int lockoutRound = user.getLockoutRound() != null ? user.getLockoutRound() : 0;
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                lockoutRound += 1;
                user.setAccountLockedUntil(OffsetDateTime.now(ZoneOffset.UTC).plus(LOCKOUT_DURATION));
                user.setLockoutRound(lockoutRound);
                newlyLocked = true;
            }
            userRepository.save(user);
            if (newlyLocked) {
                trackerEmitter.emitAccountLocked(null, user.getId(), attempts, lockoutRound);
            }
            trackerEmitter.emitLoginFailed(null, user.getId(), "INVALID_CREDENTIALS");
            throw new BadCredentialsException("Invalid username or password.");
        }

        boolean wasLocked = user.getAccountLockedUntil() != null;
        user.setFailedLoginAttempts(0);
        user.setAccountLockedUntil(null);
        userRepository.save(user);

        Set<PlatformRole> roles = effectiveAccessService.resolvePlatformRoles(user.getId());
        boolean superAdmin = roles.contains(PlatformRole.KULE_SUPER_ADMIN);
        List<AuthDtos.OrganizationSummary> orgs = effectiveAccessService.resolveAuthorizedOrgs(user.getId(), superAdmin);

        UUID activeOrgId = null;
        if (!orgs.isEmpty()) {
            // Prefer default org if user is a direct member, otherwise first direct org
            activeOrgId = orgs.stream()
                    .filter(o -> o.directMember() && o.isDefault())
                    .map(AuthDtos.OrganizationSummary::id)
                    .findFirst()
                    .orElseGet(() -> orgs.stream()
                            .filter(AuthDtos.OrganizationSummary::directMember)
                            .map(AuthDtos.OrganizationSummary::id)
                            .findFirst()
                            .orElse(superAdmin ? null : orgs.get(0).id()));
        }

        if (activeOrgId == null && !superAdmin) {
            trackerEmitter.emitLoginFailed(null, user.getId(), "NO_ACTIVE_ORG");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "User is not assigned to any active organization.");
        }

        AuthDtos.SessionResponse session = mintSession(user, activeOrgId, false, null, httpResp);

        if (wasLocked) {
            trackerEmitter.emitAccountUnlocked(activeOrgId, user.getId(), null);
        }

        auditLogService.record(
                user.getId(), user.getUsername(), "LOGIN",
                null, activeOrgId, "USER", user.getId(),
                superAdmin, null, null, null, httpReq
        );
        trackerEmitter.emitLoginSucceeded(activeOrgId, user.getId());

        return session;
    }

    @Transactional
    public AuthDtos.SessionResponse refresh(HttpServletRequest httpReq, HttpServletResponse httpResp) {
        String rawRefresh = readRefreshCookie(httpReq);
        if (rawRefresh == null || rawRefresh.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing refresh token.");
        }

        String hash = sha256(rawRefresh);
        RefreshToken token = refreshTokenRepository.findByTokenHash(hash)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or revoked refresh token."));

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        // M1: Reuse detection — if a previously rotated/revoked token is replayed, revoke the whole family
        if (token.getRevokedAt() != null) {
            int revokedCount = 0;
            if (token.getTokenFamilyId() != null) {
                List<RefreshToken> activeSiblings =
                        refreshTokenRepository.findByTokenFamilyIdAndRevokedAtIsNull(token.getTokenFamilyId());
                for (RefreshToken active : activeSiblings) {
                    active.setRevokedAt(now);
                    refreshTokenRepository.save(active);
                    revokedCount++;
                }
            }
            auditLogService.record(
                    token.getUserId(), "unknown", "REFRESH_TOKEN_REUSE_DETECTED",
                    token.getActiveOrgId(), token.getActiveOrgId(), "REFRESH_TOKEN", token.getId(),
                    false, "Rotated refresh token replayed; family revoked", null, null, httpReq
            );
            trackerEmitter.emitTokenReuseRevocation(
                    token.getActiveOrgId(), token.getUserId(), token.getId(), token.getTokenFamilyId(), revokedCount);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token reuse detected; session revoked.");
        }

        if (token.getExpiresAt().isBefore(now)) {
            token.setRevokedAt(now);
            refreshTokenRepository.save(token);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token expired.");
        }

        // M1: Enforce absolute act-as expiration (never extend across refreshes)
        boolean isActAs = Boolean.TRUE.equals(token.getActAs());
        OffsetDateTime actAsExpiresAt = token.getActAsExpiresAt();
        if (isActAs && actAsExpiresAt != null && !actAsExpiresAt.isAfter(now)) {
            token.setRevokedAt(now);
            refreshTokenRepository.save(token);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Act-As session expired.");
        }

        User user = userRepository.findById(token.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found."));

        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            token.setRevokedAt(now);
            refreshTokenRepository.save(token);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account inactive.");
        }

        // M1: Re-verify org membership (or super admin) on every refresh
        Set<PlatformRole> roles = effectiveAccessService.resolvePlatformRoles(user.getId());
        boolean superAdmin = roles.contains(PlatformRole.KULE_SUPER_ADMIN);
        if (token.getActiveOrgId() != null && !superAdmin) {
            Set<UUID> directOrgIds = effectiveAccessService.resolveDirectOrgIds(user.getId());
            if (!directOrgIds.contains(token.getActiveOrgId())) {
                token.setRevokedAt(now);
                refreshTokenRepository.save(token);
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, DENIED_ORG_MSG);
            }
        }

        // Rotate refresh token within the same token family
        token.setRevokedAt(now);
        refreshTokenRepository.save(token);

        UUID familyId = token.getTokenFamilyId() != null ? token.getTokenFamilyId() : UUID.randomUUID();
        return mintSession(user, token.getActiveOrgId(), isActAs, token.getActAsReason(),
                familyId, actAsExpiresAt, httpResp);
    }

    @Transactional
    public void logout(HttpServletRequest httpReq, HttpServletResponse httpResp) {
        String rawRefresh = readRefreshCookie(httpReq);
        if (rawRefresh != null && !rawRefresh.isBlank()) {
            refreshTokenRepository.findByTokenHashAndRevokedAtIsNull(sha256(rawRefresh))
                    .ifPresent(rt -> {
                        rt.setRevokedAt(OffsetDateTime.now(ZoneOffset.UTC));
                        refreshTokenRepository.save(rt);
                    });
        }
        ResponseCookie cleared = ResponseCookie.from(REFRESH_COOKIE_NAME, "")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Strict")
                .path("/api/auth")
                .maxAge(0)
                .build();
        httpResp.addHeader(HttpHeaders.SET_COOKIE, cleared.toString());
    }

    @Transactional(readOnly = true)
    public AuthDtos.SessionResponse getMe(OrgContext ctx) {
        User user = userRepository.findById(ctx.userId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found."));
        EffectiveAccessService.ComputedAccess access = effectiveAccessService.compute(user.getId(), ctx.activeOrgId());
        return toSessionResponse(null, user, ctx.activeOrgId(), ctx.actAs(), null, access);
    }

    @Transactional
    public AuthDtos.SessionResponse switchOrg(
            OrgContext ctx,
            AuthDtos.SwitchOrgRequest request,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        User user = userRepository.findById(ctx.userId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found."));

        Set<PlatformRole> roles = effectiveAccessService.resolvePlatformRoles(user.getId());
        boolean superAdmin = roles.contains(PlatformRole.KULE_SUPER_ADMIN);
        Set<UUID> directOrgIds = effectiveAccessService.resolveDirectOrgIds(user.getId());

        UUID targetOrgId = request.orgId();
        Organization targetOrg = organizationRepository.findById(targetOrgId).orElse(null);

        boolean isDirectMember = directOrgIds.contains(targetOrgId);

        // Identical 403 for unknown OR unauthorized orgs (prevents enumeration)
        if (targetOrg == null || (!superAdmin && (!isDirectMember || !"ACTIVE".equalsIgnoreCase(targetOrg.getStatus())))) {
            auditLogService.record(
                    user.getId(), user.getUsername(), "DENIED_ORG_ACCESS",
                    ctx.activeOrgId(), targetOrgId, "ORGANIZATION", targetOrgId,
                    superAdmin, request.reason(), null, null, httpReq
            );
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, DENIED_ORG_MSG);
        }

        boolean actAs = false;
        String actAsReason = null;
        if (superAdmin && !isDirectMember) {
            if (request.reason() == null || request.reason().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "A reason is required when a Kule Super Admin enters an organization without direct membership.");
            }
            actAs = true;
            actAsReason = request.reason().trim();
        }

        // Revoke previous refresh cookie if present
        String rawRefresh = readRefreshCookie(httpReq);
        if (rawRefresh != null && !rawRefresh.isBlank()) {
            refreshTokenRepository.findByTokenHashAndRevokedAtIsNull(sha256(rawRefresh))
                    .ifPresent(rt -> {
                        rt.setRevokedAt(OffsetDateTime.now(ZoneOffset.UTC));
                        refreshTokenRepository.save(rt);
                    });
        }

        AuthDtos.SessionResponse session = mintSession(user, targetOrgId, actAs, actAsReason, httpResp);

        auditLogService.record(
                user.getId(), user.getUsername(), actAs ? "ACT_AS_START" : "ORG_SWITCH",
                ctx.activeOrgId(), targetOrgId, "ORGANIZATION", targetOrgId,
                superAdmin, actAsReason, null, null, httpReq
        );
        if (actAs) {
            trackerEmitter.emitActAsStarted(targetOrgId, user.getId());
        } else if (ctx.actAs()) {
            trackerEmitter.emitActAsEnded(ctx.activeOrgId(), user.getId());
        }

        return session;
    }

    @Transactional
    public AuthDtos.SessionResponse enterPlatformMode(
            OrgContext ctx,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        User user = userRepository.findById(ctx.userId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found."));

        Set<PlatformRole> roles = effectiveAccessService.resolvePlatformRoles(user.getId());
        if (!roles.contains(PlatformRole.KULE_SUPER_ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Platform mode is restricted to Kule Super Admin.");
        }

        AuthDtos.SessionResponse session = mintSession(user, null, false, null, httpResp);

        auditLogService.record(
                user.getId(), user.getUsername(), "PLATFORM_MODE_ENTER",
                ctx.activeOrgId(), null, "PLATFORM", null,
                true, null, null, null, httpReq
        );
        if (ctx.actAs()) {
            trackerEmitter.emitActAsEnded(ctx.activeOrgId(), user.getId());
        }
        trackerEmitter.emitPlatformModeChanged(ctx.activeOrgId(), user.getId(), "PLATFORM");

        return session;
    }

    private AuthDtos.SessionResponse mintSession(
            User user,
            UUID activeOrgId,
            boolean actAs,
            String actAsReason,
            HttpServletResponse httpResp
    ) {
        OffsetDateTime absoluteActAsExpiry = actAs
                ? OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(actAsTtlMinutes)
                : null;
        return mintSession(user, activeOrgId, actAs, actAsReason, UUID.randomUUID(), absoluteActAsExpiry, httpResp);
    }

    private AuthDtos.SessionResponse mintSession(
            User user,
            UUID activeOrgId,
            boolean actAs,
            String actAsReason,
            UUID tokenFamilyId,
            OffsetDateTime absoluteActAsExpiresAt,
            HttpServletResponse httpResp
    ) {
        EffectiveAccessService.ComputedAccess access = effectiveAccessService.compute(user.getId(), activeOrgId);

        TokenClaims claims = new TokenClaims(
                user.getId(),
                user.getUsername(),
                activeOrgId,
                actAs,
                access.superAdmin(),
                access.platformRoles(),
                access.appTiers(),
                access.assetGrants()
        );
        String accessToken = jwtTokenProvider.generateToken(claims);

        // Mint and persist opaque refresh token
        String rawRefresh = generateOpaqueToken();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime expiresAt = (actAs && absoluteActAsExpiresAt != null)
                ? absoluteActAsExpiresAt
                : now.plusDays(refreshTokenTtlDays);
        Duration cookieMaxAge = Duration.between(now, expiresAt);
        if (cookieMaxAge.isNegative()) {
            cookieMaxAge = Duration.ZERO;
        }

        RefreshToken refreshEntity = RefreshToken.builder()
                .userId(user.getId())
                .tokenHash(sha256(rawRefresh))
                .tokenFamilyId(tokenFamilyId != null ? tokenFamilyId : UUID.randomUUID())
                .activeOrgId(activeOrgId)
                .actAs(actAs)
                .actAsReason(actAsReason)
                .actAsExpiresAt(actAs ? absoluteActAsExpiresAt : null)
                .expiresAt(expiresAt)
                .build();
        refreshTokenRepository.save(refreshEntity);

        ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE_NAME, rawRefresh)
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Strict")
                .path("/api/auth")
                .maxAge(cookieMaxAge)
                .build();
        httpResp.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        return toSessionResponse(accessToken, user, activeOrgId, actAs, actAsReason, access);
    }

    private AuthDtos.SessionResponse toSessionResponse(
            String accessToken,
            User user,
            UUID activeOrgId,
            boolean actAs,
            String actAsReason,
            EffectiveAccessService.ComputedAccess access
    ) {
        Map<String, String> appTiers = new LinkedHashMap<>();
        access.appTiers().forEach((k, v) -> appTiers.put(k.getCode(), v.name()));

        List<AuthDtos.AssetGrantDto> resourceGrants = access.assetGrants().stream()
                .map(g -> new AuthDtos.AssetGrantDto(g.app(), g.resourceType(), g.resourceId(), g.level().name()))
                .toList();

        return new AuthDtos.SessionResponse(
                accessToken,
                new AuthDtos.UserSummary(
                        user.getId(),
                        user.getUsername(),
                        user.getDisplayName() != null ? user.getDisplayName() : user.getUsername(),
                        user.getFirstName(),
                        user.getLastName(),
                        user.getStatus()
                ),
                access.organizations(),
                activeOrgId,
                actAs,
                actAsReason,
                access.superAdmin(),
                access.orgAdmin(),
                access.platformRoles().stream().map(PlatformRole::name).sorted().toList(),
                access.accessibleApps(),
                appTiers,
                resourceGrants
        );
    }

    private String readRefreshCookie(HttpServletRequest req) {
        if (req == null || req.getCookies() == null) {
            return null;
        }
        for (Cookie c : req.getCookies()) {
            if (REFRESH_COOKIE_NAME.equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    private static String generateOpaqueToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
