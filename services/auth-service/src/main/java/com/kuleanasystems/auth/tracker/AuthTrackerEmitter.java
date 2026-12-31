package com.kuleanasystems.auth.tracker;

import com.kuleanasystems.auth.tracker.TrackerEventDtos.AuditOnlyEvent;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.CanonicalPayload;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.Delta;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.ProcessHopEvent;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.What;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.When;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.Who;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.Why;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Policy-compliant emitter for {@code auth-service} ({@code access}) events.
 *
 * <p>Builds canonical {@code Who/What/When/Delta/Why} payloads using strictly
 * opaque identifiers ({@code userId}, {@code groupId}, {@code orgId}) with
 * zero raw PII (no names, usernames, emails, IPs, tokens, or free-text reasons).
 */
@Service
public class AuthTrackerEmitter {

    private final TrackerEventClient client;

    public AuthTrackerEmitter(TrackerEventClient client) {
        this.client = client;
    }

    // --- USER_LIFECYCLE Process Hops ---

    public void emitUserCreated(
            UUID orgId,
            UUID userId,
            UUID actorId,
            boolean invited,
            Collection<UUID> initialGroupIds,
            String reasonCode
    ) {
        if (userId == null) return;
        OffsetDateTime now = nowUtc();
        String stepKey = invited ? "INVITED" : "CREATED";
        List<String> groupIdStrings = toSortedIdList(initialGroupIds);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", "ACTIVE");
        after.put("groupIds", groupIdStrings);
        if (orgId != null) {
            after.put("orgId", orgId.toString());
        }

        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : userId.toString(), "USER", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "USER_ACCOUNT", userId.toString(),
                        invited ? "User account invited" : "User account created"),
                new When(now),
                new Delta(List.of("status", "groupIds"), null, after),
                new Why(reasonCode != null ? reasonCode : (invited ? "USER_INVITED" : "USER_CREATED"), null, null)
        );

        ProcessHopEvent event = new ProcessHopEvent(
                "auth:user:" + userId + ":" + stepKey + ":INIT",
                TrackerEventDtos.USER_LIFECYCLE,
                userId.toString(),
                null,
                null,
                stepKey,
                "START",
                "ACTIVE",
                userId.toString(),
                null,
                now,
                payload,
                null,
                null
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitUserActivated(UUID orgId, UUID userId, String reasonCode) {
        if (userId == null) return;
        OffsetDateTime now = nowUtc();
        CanonicalPayload payload = new CanonicalPayload(
                new Who(userId.toString(), "USER", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "USER_ACCOUNT", userId.toString(), "User account activated"),
                new When(now),
                new Delta(List.of("status"), null, Map.of("status", "ACTIVE")),
                new Why(reasonCode != null ? reasonCode : "USER_ACTIVATED", null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:user:" + userId + ":ACTIVATED:INIT",
                TrackerEventDtos.USER_LIFECYCLE,
                userId.toString(),
                null,
                null,
                "ACTIVATED",
                "ADVANCE",
                "ACTIVE",
                userId.toString(),
                null,
                now,
                payload,
                null,
                null
        );
        client.emitProcessHop(orgId, event);
    }

    // --- ORGANIZATION_LIFECYCLE Process Hops ---

    public void emitOrganizationCreated(UUID orgId, UUID actorId, List<String> enabledAppCodes) {
        if (orgId == null) return;
        OffsetDateTime now = nowUtc();
        List<String> appCodes = toSortedStringList(enabledAppCodes);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", "ACTIVE");
        after.put("enabledAppCodes", appCodes);

        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : "system", actorId != null ? "USER" : "SYSTEM", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "ORGANIZATION", orgId.toString(), "Organization created"),
                new When(now),
                new Delta(List.of("status", "enabledAppCodes"), null, after),
                new Why("ORGANIZATION_CREATED", null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:organization:" + orgId + ":CREATED:INIT",
                TrackerEventDtos.ORGANIZATION_LIFECYCLE,
                orgId.toString(),
                null,
                null,
                "CREATED",
                "START",
                "ACTIVE",
                actorId != null ? actorId.toString() : null,
                null,
                now,
                payload,
                null,
                null
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitOrganizationUpdated(
            UUID orgId,
            UUID actorId,
            String previousStatus,
            String newStatus,
            List<String> changedFields
    ) {
        if (orgId == null) return;
        String prev = previousStatus != null ? previousStatus.trim().toUpperCase(Locale.ROOT) : null;
        String next = newStatus != null ? newStatus.trim().toUpperCase(Locale.ROOT) : null;

        String stepKey;
        String status;
        String reasonCode;
        if ("SUSPENDED".equals(next) && !"SUSPENDED".equals(prev)) {
            stepKey = "SUSPENDED";
            status = "SUSPENDED";
            reasonCode = "ORGANIZATION_SUSPENDED";
        } else if ("ACTIVE".equals(next) && "SUSPENDED".equals(prev)) {
            stepKey = "REACTIVATED";
            status = "ACTIVE";
            reasonCode = "ORGANIZATION_REACTIVATED";
        } else {
            stepKey = "CONFIGURED";
            status = next != null ? next : "ACTIVE";
            reasonCode = "ORGANIZATION_CONFIGURED";
        }

        List<String> fields = toSortedStringList(changedFields);
        OffsetDateTime now = nowUtc();
        Map<String, Object> before = prev != null ? Map.of("status", prev) : null;
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", status);
        after.put("changedFieldCount", fields.size());

        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : "system", actorId != null ? "USER" : "SYSTEM", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "ORGANIZATION", orgId.toString(),
                        "SUSPENDED".equals(stepKey) ? "Organization suspended"
                                : "REACTIVATED".equals(stepKey) ? "Organization reactivated"
                                : "Organization configured"),
                new When(now),
                new Delta(fields, before, after),
                new Why(reasonCode, null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:organization:" + orgId + ":" + stepKey + ":" + UUID.randomUUID(),
                TrackerEventDtos.ORGANIZATION_LIFECYCLE,
                orgId.toString(),
                null,
                null,
                stepKey,
                "ADVANCE",
                status,
                actorId != null ? actorId.toString() : null,
                null,
                now,
                payload,
                null,
                null
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitOrganizationAppsUpdated(UUID orgId, UUID actorId, List<String> enabledAppCodes) {
        if (orgId == null) return;
        OffsetDateTime now = nowUtc();
        List<String> appCodes = toSortedStringList(enabledAppCodes);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("enabledAppCodes", appCodes);

        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : "system", actorId != null ? "USER" : "SYSTEM", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "ORGANIZATION", orgId.toString(), "Organization enabled apps updated"),
                new When(now),
                new Delta(List.of("enabledAppCodes"), null, after),
                new Why("ORGANIZATION_APPS_UPDATED", null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:organization:" + orgId + ":APPS_UPDATED:" + UUID.randomUUID(),
                TrackerEventDtos.ORGANIZATION_LIFECYCLE,
                orgId.toString(),
                null,
                null,
                "APPS_UPDATED",
                "ADVANCE",
                "ACTIVE",
                actorId != null ? actorId.toString() : null,
                null,
                now,
                payload,
                null,
                null
        );
        client.emitProcessHop(orgId, event);
    }

    // --- USER_ACCESS_LIFECYCLE Child Process Hops (under ORGANIZATION_LIFECYCLE) ---

    public void emitUserAccessProvisioned(
            UUID orgId,
            UUID userId,
            UUID actorId,
            List<UUID> initialGroupIds,
            String reasonCode
    ) {
        if (orgId == null || userId == null) return;
        OffsetDateTime now = nowUtc();
        List<String> groupIdStrings = toSortedIdList(initialGroupIds);
        String accessExternalId = orgId + ":" + userId;
        String safeReason = (reasonCode != null && !reasonCode.isBlank()) ? reasonCode : "USER_ACCESS_PROVISIONED";

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("orgId", orgId.toString());
        after.put("userId", userId.toString());
        after.put("groupIds", groupIdStrings);

        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : userId.toString(), "USER", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "USER_ORG_ACCESS", accessExternalId,
                        "User organization access provisioned"),
                new When(now),
                new Delta(List.of("groupIds"), null, after),
                new Why(safeReason, null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:user_access:" + orgId + ":" + userId + ":PROVISIONED:INIT",
                TrackerEventDtos.USER_ACCESS_LIFECYCLE,
                accessExternalId,
                null,
                null,
                "PROVISIONED",
                "START",
                "ACTIVE",
                userId.toString(),
                null,
                now,
                payload,
                TrackerEventDtos.ORGANIZATION_LIFECYCLE,
                orgId.toString()
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitUserGroupsUpdated(
            UUID orgId,
            UUID userId,
            UUID actorId,
            Collection<UUID> addedGroupIds,
            Collection<UUID> removedGroupIds,
            Collection<UUID> currentGroupIds
    ) {
        if (orgId == null || userId == null) return;
        List<String> added = toSortedIdList(addedGroupIds);
        List<String> removed = toSortedIdList(removedGroupIds);
        if (added.isEmpty() && removed.isEmpty()) {
            return;
        }
        boolean revoked = currentGroupIds != null && currentGroupIds.isEmpty();
        String stepKey = revoked ? "REVOKED" : "GROUPS_UPDATED";
        String action = revoked ? "COMPLETE" : "ADVANCE";
        String status = revoked ? "REVOKED" : "ACTIVE";
        String accessExternalId = orgId + ":" + userId;
        OffsetDateTime now = nowUtc();

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("removedGroupIds", removed);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("addedGroupIds", added);
        if (currentGroupIds != null) {
            after.put("groupIds", toSortedIdList(currentGroupIds));
        }

        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : "system", actorId != null ? "USER" : "SYSTEM", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "USER_ORG_ACCESS", accessExternalId,
                        revoked ? "User organization access revoked" : "User organization group memberships updated"),
                new When(now),
                new Delta(List.of("groupIds"), before, after),
                new Why(revoked ? "USER_ACCESS_REVOKED" : "GROUPS_UPDATED", null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:user_access:" + orgId + ":" + userId + ":" + stepKey + ":" + UUID.randomUUID(),
                TrackerEventDtos.USER_ACCESS_LIFECYCLE,
                accessExternalId,
                null,
                null,
                stepKey,
                action,
                status,
                userId.toString(),
                null,
                now,
                payload,
                TrackerEventDtos.ORGANIZATION_LIFECYCLE,
                orgId.toString()
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitUserDeactivated(UUID orgId, UUID userId, UUID actorId, boolean removed, String reasonCode) {
        if (userId == null) return;
        OffsetDateTime now = nowUtc();
        String stepKey = removed ? "REMOVED" : "DEACTIVATED";
        String targetStatus = removed ? "REMOVED" : "INACTIVE";
        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : "system", actorId != null ? "USER" : "SYSTEM", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "USER_ACCOUNT", userId.toString(),
                        removed ? "User removed from organization" : "User account deactivated"),
                new When(now),
                new Delta(List.of("status"), Map.of("status", "ACTIVE"), Map.of("status", targetStatus)),
                new Why(reasonCode != null ? reasonCode : stepKey, null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:user:" + userId + ":" + stepKey + ":" + UUID.randomUUID(),
                TrackerEventDtos.USER_LIFECYCLE,
                userId.toString(),
                null,
                null,
                stepKey,
                "COMPLETE",
                targetStatus,
                userId.toString(),
                null,
                now,
                payload,
                null,
                null
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitUserProfileUpdated(UUID orgId, UUID userId, UUID actorId, List<String> changedFields) {
        if (userId == null) return;
        List<String> fields = changedFields == null ? List.of() : changedFields.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .sorted()
                .toList();
        if (fields.isEmpty()) {
            return;
        }
        OffsetDateTime now = nowUtc();
        CanonicalPayload payload = new CanonicalPayload(
                new Who(actorId != null ? actorId.toString() : userId.toString(), "USER", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "USER_ACCOUNT", userId.toString(), "User profile updated"),
                new When(now),
                new Delta(fields, null, Map.of("changedFieldCount", fields.size())),
                new Why("PROFILE_UPDATED", null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:user:" + userId + ":PROFILE_UPDATED:" + UUID.randomUUID(),
                TrackerEventDtos.USER_LIFECYCLE,
                userId.toString(),
                null,
                null,
                "PROFILE_UPDATED",
                "ADVANCE",
                "ACTIVE",
                userId.toString(),
                null,
                now,
                payload,
                null,
                null
        );
        client.emitProcessHop(orgId, event);
    }

    // --- PASSWORD_RESET_LIFECYCLE Child Process Hops ---

    public void emitPasswordResetRequested(UUID orgId, UUID userId, UUID resetId, UUID actorId, String reasonCode) {
        if (resetId == null) return;
        OffsetDateTime now = nowUtc();
        String safeReason = (reasonCode != null && !reasonCode.isBlank()) ? reasonCode : "PASSWORD_RESET_REQUESTED";
        String safeActorId = actorId != null ? actorId.toString() : (userId != null ? userId.toString() : "system");
        String actorType = (actorId != null || userId != null) ? "USER" : "SYSTEM";
        CanonicalPayload payload = new CanonicalPayload(
                new Who(safeActorId, actorType, null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "PASSWORD_RESET", resetId.toString(), "Password reset requested"),
                new When(now),
                new Delta(List.of("status"), null, Map.of("status", "REQUESTED")),
                new Why(safeReason, null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:password_reset:" + resetId + ":REQUESTED:INIT",
                TrackerEventDtos.PASSWORD_RESET_LIFECYCLE,
                resetId.toString(),
                null,
                null,
                "REQUESTED",
                "START",
                "ACTIVE",
                userId != null ? userId.toString() : null,
                null,
                now,
                payload,
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitPasswordResetCompleted(UUID orgId, UUID userId, UUID resetId) {
        if (resetId == null) return;
        OffsetDateTime now = nowUtc();
        String safeActorId = userId != null ? userId.toString() : "system";
        String actorType = userId != null ? "USER" : "SYSTEM";
        CanonicalPayload payload = new CanonicalPayload(
                new Who(safeActorId, actorType, null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "PASSWORD_RESET", resetId.toString(), "Password reset completed"),
                new When(now),
                new Delta(List.of("status"), Map.of("status", "REQUESTED"), Map.of("status", "COMPLETED")),
                new Why("PASSWORD_RESET_COMPLETED", null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:password_reset:" + resetId + ":COMPLETED:FINAL",
                TrackerEventDtos.PASSWORD_RESET_LIFECYCLE,
                resetId.toString(),
                null,
                null,
                "COMPLETED",
                "COMPLETE",
                "COMPLETED",
                userId != null ? userId.toString() : null,
                null,
                now,
                payload,
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null
        );
        client.emitProcessHop(orgId, event);
    }

    public void emitPasswordResetExpiredOrFailed(UUID orgId, UUID userId, UUID resetId, boolean expired, String reasonCode) {
        if (resetId == null) return;
        OffsetDateTime now = nowUtc();
        String stepKey = expired ? "EXPIRED" : "FAILED";
        String safeReason = (reasonCode != null && !reasonCode.isBlank()) ? reasonCode : (expired ? "TOKEN_EXPIRED" : "RESET_FAILED");
        CanonicalPayload payload = new CanonicalPayload(
                new Who("system", "SYSTEM", null, null),
                new What(TrackerEventDtos.SOURCE_SERVICE, "PASSWORD_RESET", resetId.toString(),
                        expired ? "Password reset expired" : "Password reset failed"),
                new When(now),
                new Delta(List.of("status"), Map.of("status", "REQUESTED"), Map.of("status", stepKey)),
                new Why(safeReason, null, null)
        );
        ProcessHopEvent event = new ProcessHopEvent(
                "auth:password_reset:" + resetId + ":" + stepKey + ":FINAL",
                TrackerEventDtos.PASSWORD_RESET_LIFECYCLE,
                resetId.toString(),
                null,
                null,
                stepKey,
                "FAIL",
                "FAILED",
                userId != null ? userId.toString() : null,
                null,
                now,
                payload,
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null
        );
        client.emitProcessHop(orgId, event);
    }

    // --- Audit-Only Events ---

    public void emitGroupAudit(
            UUID orgId,
            UUID actorId,
            String action,
            UUID groupId,
            Map<String, Object> before,
            Map<String, Object> after
    ) {
        emitAudit(orgId, actorId, "USER", action, "AUTH_GROUP",
                groupId != null ? groupId.toString() : null,
                "SUCCESS", action, null, before, after,
                "Group lifecycle event");
    }

    public void emitSubAppTierMatrixUpdated(
            UUID orgId,
            UUID actorId,
            String entityId,
            Map<String, Object> after
    ) {
        emitAudit(orgId, actorId, "USER", "SUBAPP_TIER_MATRIX_UPDATED", "SUBAPP_ACCESS",
                entityId, "SUCCESS", "SUBAPP_TIER_MATRIX_UPDATED", null, null, after,
                "Sub-app tier matrix updated");
    }

    public void emitAssetPermissionUpdated(
            UUID orgId,
            UUID actorId,
            UUID groupId,
            String subAppCode,
            int permissionCount
    ) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("subAppCode", subAppCode);
        after.put("permissionCount", permissionCount);
        emitAudit(orgId, actorId, "USER", "ASSET_PERMISSION_UPDATED", "ASSET_GRANT",
                groupId != null ? groupId.toString() : null,
                "SUCCESS", "ASSET_PERMISSION_UPDATED", null, null, after,
                "Group asset permissions updated");
    }

    public void emitActAsStarted(UUID targetOrgId, UUID actorId) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("actAs", true);
        if (targetOrgId != null) {
            after.put("targetOrgId", targetOrgId.toString());
        }
        emitAudit(targetOrgId, actorId, "USER", "ACT_AS_STARTED", "SECURITY_SESSION",
                targetOrgId != null ? targetOrgId.toString() : "platform",
                "SUCCESS", "SUPER_ADMIN_ACT_AS",
                targetOrgId != null ? targetOrgId.toString() : null,
                null, after, "Super-admin ACT_AS session started");
    }

    public void emitActAsEnded(UUID previousOrgId, UUID actorId) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("actAs", false);
        if (previousOrgId != null) {
            after.put("previousOrgId", previousOrgId.toString());
        }
        emitAudit(previousOrgId, actorId, "USER", "ACT_AS_ENDED", "SECURITY_SESSION",
                previousOrgId != null ? previousOrgId.toString() : "platform",
                "SUCCESS", "ACT_AS_ENDED", null, null, after,
                "Super-admin ACT_AS session ended");
    }

    public void emitPlatformModeChanged(UUID fromOrgId, UUID actorId, String mode) {
        Map<String, Object> before = fromOrgId != null ? Map.of("activeOrgId", fromOrgId.toString()) : null;
        Map<String, Object> after = Map.of("mode", mode != null ? mode : "PLATFORM");
        emitAudit(fromOrgId, actorId, "USER", "PLATFORM_MODE_CHANGED", "SECURITY_SESSION",
                actorId != null ? actorId.toString() : "platform",
                "SUCCESS", "PLATFORM_MODE_CHANGED", null, before, after,
                "Platform mode toggled");
    }

    public void emitAccountLocked(UUID orgId, UUID userId, int failedAttempts, int lockoutRound) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("locked", true);
        after.put("failedLoginAttempts", failedAttempts);
        after.put("lockoutRound", lockoutRound);
        emitAudit(orgId, userId, "SYSTEM", "ACCOUNT_LOCKED", "USER_ACCOUNT",
                userId != null ? userId.toString() : null,
                "LOCKED", "MAX_FAILED_ATTEMPTS", null, null, after,
                "User account locked after repeated failed attempts",
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null);
    }

    public void emitAccountUnlocked(UUID orgId, UUID userId, UUID actorId) {
        emitAudit(orgId, actorId, actorId != null ? "USER" : "SYSTEM", "ACCOUNT_UNLOCKED", "USER_ACCOUNT",
                userId != null ? userId.toString() : null,
                "SUCCESS", "ACCOUNT_UNLOCKED", null, Map.of("locked", true), Map.of("locked", false),
                "User account unlocked",
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null);
    }

    public void emitTokenReuseRevocation(UUID orgId, UUID userId, UUID tokenId, UUID tokenFamilyId, int revokedCount) {
        Map<String, Object> after = new LinkedHashMap<>();
        if (userId != null) {
            after.put("userId", userId.toString());
        }
        if (tokenFamilyId != null) {
            after.put("tokenFamilyId", tokenFamilyId.toString());
        }
        after.put("revokedCount", revokedCount);
        emitAudit(orgId, userId, "SYSTEM", "TOKEN_REUSE_REVOCATION", "REFRESH_TOKEN",
                tokenId != null ? tokenId.toString() : null,
                "BREACH", "REFRESH_TOKEN_REUSE_DETECTED", null, null, after,
                "Refresh token reuse detected; token family revoked",
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null);
    }

    public void emitLoginSucceeded(UUID orgId, UUID userId) {
        String entityId = userId != null ? userId.toString() : "UNKNOWN";
        Map<String, Object> after = Map.of("authenticated", true);
        emitAudit(orgId, userId, userId != null ? "USER" : "SYSTEM", "USER_LOGIN_SUCCEEDED", "SECURITY_SESSION",
                entityId, "SUCCESS", "USER_LOGIN_SUCCEEDED", null, null, after,
                "User signed in",
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null);
    }

    public void emitLoginFailed(UUID orgId, UUID userId, String reasonCode) {
        String entityId = userId != null ? userId.toString() : "UNKNOWN";
        String safeReason = (reasonCode != null && !reasonCode.isBlank()) ? reasonCode : "INVALID_CREDENTIALS";
        Map<String, Object> after = Map.of("authenticated", false);
        emitAudit(orgId, userId, userId != null ? "USER" : "SYSTEM", "USER_LOGIN_FAILED", "SECURITY_SESSION",
                entityId, "FAILURE", safeReason, null, null, after,
                "User sign-in failed",
                userId != null ? TrackerEventDtos.USER_LIFECYCLE : null,
                userId != null ? userId.toString() : null);
    }

    private void emitAudit(
            UUID orgId,
            UUID actorId,
            String actorType,
            String action,
            String entityType,
            String entityId,
            String outcome,
            String reasonCode,
            String onBehalfOf,
            Map<String, Object> before,
            Map<String, Object> after,
            String summary
    ) {
        emitAudit(orgId, actorId, actorType, action, entityType, entityId, outcome, reasonCode,
                onBehalfOf, before, after, summary, null, null);
    }

    private void emitAudit(
            UUID orgId,
            UUID actorId,
            String actorType,
            String action,
            String entityType,
            String entityId,
            String outcome,
            String reasonCode,
            String onBehalfOf,
            Map<String, Object> before,
            Map<String, Object> after,
            String summary,
            String processDefCode,
            String externalId
    ) {
        OffsetDateTime now = nowUtc();
        String safeEntityId = entityId != null ? entityId : "unknown";
        String safeActorId = actorId != null ? actorId.toString() : "system";
        List<String> changedFields = after != null ? new ArrayList<>(after.keySet()) : List.of();
        CanonicalPayload metadata = new CanonicalPayload(
                new Who(safeActorId, actorType, null, onBehalfOf),
                new What(TrackerEventDtos.SOURCE_SERVICE, entityType, safeEntityId, summary),
                new When(now),
                new Delta(changedFields, before, after),
                new Why(reasonCode, null, null)
        );
        AuditOnlyEvent event = new AuditOnlyEvent(
                "auth:audit:" + entityType + ":" + safeEntityId + ":" + action + ":" + UUID.randomUUID(),
                action,
                entityType,
                safeEntityId,
                safeActorId,
                actorType,
                outcome,
                reasonCode,
                now,
                before,
                after,
                metadata,
                processDefCode,
                externalId
        );
        client.emitAuditEvent(orgId, event);
    }

    private static List<String> toSortedIdList(Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream()
                .filter(Objects::nonNull)
                .map(UUID::toString)
                .distinct()
                .sorted()
                .toList();
    }

    private static List<String> toSortedStringList(Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .sorted()
                .toList();
    }

    private static OffsetDateTime nowUtc() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }
}
