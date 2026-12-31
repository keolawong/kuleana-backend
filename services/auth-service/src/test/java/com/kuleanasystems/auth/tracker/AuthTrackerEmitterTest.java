package com.kuleanasystems.auth.tracker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.AuditOnlyEvent;
import com.kuleanasystems.auth.tracker.TrackerEventDtos.ProcessHopEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withAccepted;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;

class AuthTrackerEmitterTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private TrackerEventClient mockClient;
    private AuthTrackerEmitter emitter;

    @BeforeEach
    void setUp() {
        mockClient = mock(TrackerEventClient.class);
        emitter = new AuthTrackerEmitter(mockClient);
    }

    @Test
    void emitUserCreatedProducesCanonicalZeroPiiPayloadAndDeterministicKey() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID groupA = UUID.randomUUID();
        UUID groupB = UUID.randomUUID();

        emitter.emitUserCreated(orgId, userId, actorId, false, List.of(groupB, groupA), "ADMIN_CREATE");

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.idempotencyKey()).isEqualTo("auth:user:" + userId + ":CREATED:INIT");
        assertThat(event.processDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(userId.toString());
        assertThat(event.stepKey()).isEqualTo("CREATED");
        assertThat(event.action()).isEqualTo("START");
        assertThat(event.payload().who().actorId()).isEqualTo(actorId.toString());
        assertThat(event.payload().what().sourceService()).isEqualTo("auth-service");
        assertThat(event.payload().when().occurredAt()).isNotNull();
        assertThat(event.payload().delta().changedFields()).contains("status", "groupIds");
        assertThat(event.payload().why().reasonCode()).isEqualTo("ADMIN_CREATE");

        String json = objectMapper.writeValueAsString(event).toLowerCase();
        assertThat(json)
                .doesNotContain("username")
                .doesNotContain("firstname")
                .doesNotContain("lastname")
                .doesNotContain("displayname")
                .doesNotContain("email")
                .doesNotContain("password");
    }

    @Test
    void emitUserGroupsUpdatedRollsUpAddedAndRemovedIdsUnderOrganizationLifecycle() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID added = UUID.randomUUID();
        UUID removed = UUID.randomUUID();

        emitter.emitUserGroupsUpdated(orgId, userId, actorId, List.of(added), List.of(removed), List.of(added));

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.processDefCode()).isEqualTo("USER_ACCESS_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(orgId + ":" + userId);
        assertThat(event.parentProcessDefCode()).isEqualTo("ORGANIZATION_LIFECYCLE");
        assertThat(event.parentExternalId()).isEqualTo(orgId.toString());
        assertThat(event.stepKey()).isEqualTo("GROUPS_UPDATED");
        assertThat(event.action()).isEqualTo("ADVANCE");
        assertThat(event.status()).isEqualTo("ACTIVE");
        assertThat(event.idempotencyKey()).startsWith("auth:user_access:" + orgId + ":" + userId + ":GROUPS_UPDATED:");
        assertThat(event.payload().delta().before()).containsKey("removedGroupIds");
        assertThat(event.payload().delta().after()).containsKey("addedGroupIds");
    }

    @Test
    void emitUserGroupsUpdatedEmitsRevokedWhenResultingGroupsEmpty() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID removed = UUID.randomUUID();

        emitter.emitUserGroupsUpdated(orgId, userId, actorId, List.of(), List.of(removed), List.of());

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.processDefCode()).isEqualTo("USER_ACCESS_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(orgId + ":" + userId);
        assertThat(event.parentProcessDefCode()).isEqualTo("ORGANIZATION_LIFECYCLE");
        assertThat(event.parentExternalId()).isEqualTo(orgId.toString());
        assertThat(event.stepKey()).isEqualTo("REVOKED");
        assertThat(event.action()).isEqualTo("COMPLETE");
        assertThat(event.status()).isEqualTo("REVOKED");
        assertThat(event.idempotencyKey()).startsWith("auth:user_access:" + orgId + ":" + userId + ":REVOKED:");
    }

    @Test
    void emitOrganizationLifecycleEventsProduceZeroPiiPayloads() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        emitter.emitOrganizationCreated(orgId, actorId, List.of("tracker", "access"));
        emitter.emitOrganizationUpdated(orgId, actorId, "ACTIVE", "SUSPENDED", List.of("status", "name"));
        emitter.emitOrganizationUpdated(orgId, actorId, "SUSPENDED", "ACTIVE", List.of("status"));
        emitter.emitOrganizationUpdated(orgId, actorId, "ACTIVE", "ACTIVE", List.of("description"));
        emitter.emitOrganizationAppsUpdated(orgId, actorId, List.of("intake", "assets"));

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient, org.mockito.Mockito.times(5)).emitProcessHop(eq(orgId), captor.capture());

        List<ProcessHopEvent> events = captor.getAllValues();
        ProcessHopEvent created = events.get(0);
        assertThat(created.idempotencyKey()).isEqualTo("auth:organization:" + orgId + ":CREATED:INIT");
        assertThat(created.processDefCode()).isEqualTo("ORGANIZATION_LIFECYCLE");
        assertThat(created.externalId()).isEqualTo(orgId.toString());
        assertThat(created.stepKey()).isEqualTo("CREATED");
        assertThat(created.action()).isEqualTo("START");
        assertThat(created.payload().delta().after()).containsEntry("enabledAppCodes", List.of("access", "tracker"));

        assertThat(events.get(1).stepKey()).isEqualTo("SUSPENDED");
        assertThat(events.get(1).status()).isEqualTo("SUSPENDED");
        assertThat(events.get(2).stepKey()).isEqualTo("REACTIVATED");
        assertThat(events.get(2).status()).isEqualTo("ACTIVE");
        assertThat(events.get(3).stepKey()).isEqualTo("CONFIGURED");
        assertThat(events.get(4).stepKey()).isEqualTo("APPS_UPDATED");
        assertThat(events.get(4).payload().delta().after()).containsEntry("enabledAppCodes", List.of("assets", "intake"));

        for (ProcessHopEvent ev : events) {
            String json = objectMapper.writeValueAsString(ev).toLowerCase();
            assertThat(json)
                    .doesNotContain("email")
                    .doesNotContain("password")
                    .doesNotContain("username")
                    .doesNotContain("token");
        }
    }

    @Test
    void emitUserAccessProvisionedLinksToParentOrganizationLifecycleAndZeroPii() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID groupA = UUID.randomUUID();
        UUID groupB = UUID.randomUUID();

        emitter.emitUserAccessProvisioned(orgId, userId, actorId, List.of(groupB, groupA), "ADMIN_CREATE");

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.idempotencyKey()).isEqualTo("auth:user_access:" + orgId + ":" + userId + ":PROVISIONED:INIT");
        assertThat(event.processDefCode()).isEqualTo("USER_ACCESS_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(orgId + ":" + userId);
        assertThat(event.parentProcessDefCode()).isEqualTo("ORGANIZATION_LIFECYCLE");
        assertThat(event.parentExternalId()).isEqualTo(orgId.toString());
        assertThat(event.stepKey()).isEqualTo("PROVISIONED");
        assertThat(event.action()).isEqualTo("START");
        assertThat(event.status()).isEqualTo("ACTIVE");
        assertThat(event.payload().why().reasonCode()).isEqualTo("ADMIN_CREATE");

        String json = objectMapper.writeValueAsString(event).toLowerCase();
        assertThat(json)
                .doesNotContain("username")
                .doesNotContain("firstname")
                .doesNotContain("lastname")
                .doesNotContain("displayname")
                .doesNotContain("email")
                .doesNotContain("password");
    }

    @Test
    void emitLoginSucceededProducesAuditOnlyZeroPiiEvent() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        emitter.emitLoginSucceeded(orgId, userId);

        ArgumentCaptor<AuditOnlyEvent> captor = ArgumentCaptor.forClass(AuditOnlyEvent.class);
        verify(mockClient).emitAuditEvent(eq(orgId), captor.capture());

        AuditOnlyEvent event = captor.getValue();
        assertThat(event.action()).isEqualTo("USER_LOGIN_SUCCEEDED");
        assertThat(event.entityType()).isEqualTo("SECURITY_SESSION");
        assertThat(event.entityId()).isEqualTo(userId.toString());
        assertThat(event.outcome()).isEqualTo("SUCCESS");
        assertThat(event.processDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(userId.toString());
        assertThat(event.idempotencyKey()).startsWith("auth:audit:SECURITY_SESSION:" + userId + ":USER_LOGIN_SUCCEEDED:");

        String json = objectMapper.writeValueAsString(event).toLowerCase();
        assertThat(json)
                .doesNotContain("username")
                .doesNotContain("email")
                .doesNotContain("password")
                .doesNotContain("remoteaddr")
                .doesNotContain("ipaddress");
    }

    @Test
    void emitLoginFailedUsesUnknownEntityIdWhenUserMissingAndZeroPii() throws Exception {
        emitter.emitLoginFailed(null, null, "INVALID_CREDENTIALS");

        ArgumentCaptor<AuditOnlyEvent> captor = ArgumentCaptor.forClass(AuditOnlyEvent.class);
        verify(mockClient).emitAuditEvent(eq(null), captor.capture());

        AuditOnlyEvent event = captor.getValue();
        assertThat(event.action()).isEqualTo("USER_LOGIN_FAILED");
        assertThat(event.entityType()).isEqualTo("SECURITY_SESSION");
        assertThat(event.entityId()).isEqualTo("UNKNOWN");
        assertThat(event.outcome()).isEqualTo("FAILURE");
        assertThat(event.reasonCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(event.processDefCode()).isNull();
        assertThat(event.externalId()).isNull();
        assertThat(event.idempotencyKey()).startsWith("auth:audit:SECURITY_SESSION:UNKNOWN:USER_LOGIN_FAILED:");

        String json = objectMapper.writeValueAsString(event).toLowerCase();
        assertThat(json)
                .doesNotContain("username")
                .doesNotContain("email")
                .doesNotContain("password")
                .doesNotContain("remoteaddr")
                .doesNotContain("ipaddress");
    }

    @Test
    void emitLoginFailedLinksToUserLifecycleWhenUserMatched() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        emitter.emitLoginFailed(orgId, userId, "INVALID_PASSWORD");

        ArgumentCaptor<AuditOnlyEvent> captor = ArgumentCaptor.forClass(AuditOnlyEvent.class);
        verify(mockClient).emitAuditEvent(eq(orgId), captor.capture());

        AuditOnlyEvent event = captor.getValue();
        assertThat(event.action()).isEqualTo("USER_LOGIN_FAILED");
        assertThat(event.entityId()).isEqualTo(userId.toString());
        assertThat(event.processDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(userId.toString());
    }

    @Test
    void emitAccountLockChangedLinksToUserLifecycleWhenUserMatched() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        emitter.emitAccountLocked(orgId, userId, 5, 1);
        emitter.emitAccountUnlocked(orgId, userId, actorId);

        ArgumentCaptor<AuditOnlyEvent> captor = ArgumentCaptor.forClass(AuditOnlyEvent.class);
        verify(mockClient, org.mockito.Mockito.times(2)).emitAuditEvent(eq(orgId), captor.capture());

        for (AuditOnlyEvent event : captor.getAllValues()) {
            assertThat(event.processDefCode()).isEqualTo("USER_LIFECYCLE");
            assertThat(event.externalId()).isEqualTo(userId.toString());
        }
    }

    @Test
    void emitTokenReuseRevocationUsesBreachOutcomeAndZeroPii() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID tokenId = UUID.randomUUID();
        UUID familyId = UUID.randomUUID();

        emitter.emitTokenReuseRevocation(orgId, userId, tokenId, familyId, 3);

        ArgumentCaptor<AuditOnlyEvent> captor = ArgumentCaptor.forClass(AuditOnlyEvent.class);
        verify(mockClient).emitAuditEvent(eq(orgId), captor.capture());

        AuditOnlyEvent event = captor.getValue();
        assertThat(event.action()).isEqualTo("TOKEN_REUSE_REVOCATION");
        assertThat(event.entityType()).isEqualTo("REFRESH_TOKEN");
        assertThat(event.outcome()).isEqualTo("BREACH");
        assertThat(event.processDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(userId.toString());
        assertThat(event.after()).containsEntry("revokedCount", 3);
        assertThat(event.idempotencyKey()).startsWith("auth:audit:REFRESH_TOKEN:" + tokenId + ":TOKEN_REUSE_REVOCATION:");

        String json = objectMapper.writeValueAsString(event).toLowerCase();
        assertThat(json)
                .doesNotContain("username")
                .doesNotContain("tokenhash")
                .doesNotContain("rawtoken")
                .doesNotContain("password");
    }

    @Test
    void emitUserProfileUpdatedRecordsFieldNamesOnlyWithZeroPii() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        emitter.emitUserProfileUpdated(orgId, userId, actorId, List.of("displayName", "phone", "displayName", " "));

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.processDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(userId.toString());
        assertThat(event.stepKey()).isEqualTo("PROFILE_UPDATED");
        assertThat(event.action()).isEqualTo("ADVANCE");
        assertThat(event.parentProcessDefCode()).isNull();
        assertThat(event.parentExternalId()).isNull();
        assertThat(event.idempotencyKey()).startsWith("auth:user:" + userId + ":PROFILE_UPDATED:");
        assertThat(event.payload().delta().changedFields()).containsExactly("displayName", "phone");
        assertThat(event.payload().delta().before()).isNull();
        assertThat(event.payload().delta().after()).containsEntry("changedFieldCount", 2);

        String json = objectMapper.writeValueAsString(event).toLowerCase();
        assertThat(json)
                .doesNotContain("email")
                .doesNotContain("password")
                .doesNotContain("token")
                .doesNotContain("before");
    }

    @Test
    void emitPasswordResetRequestedLinksToParentUserLifecycleAndZeroPii() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID resetId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        emitter.emitPasswordResetRequested(orgId, userId, resetId, actorId, "SELF_SERVICE");

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.idempotencyKey()).isEqualTo("auth:password_reset:" + resetId + ":REQUESTED:INIT");
        assertThat(event.processDefCode()).isEqualTo("PASSWORD_RESET_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(resetId.toString());
        assertThat(event.parentProcessDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(event.parentExternalId()).isEqualTo(userId.toString());
        assertThat(event.stepKey()).isEqualTo("REQUESTED");
        assertThat(event.action()).isEqualTo("START");
        assertThat(event.payload().why().reasonCode()).isEqualTo("SELF_SERVICE");

        String json = objectMapper.writeValueAsString(event).toLowerCase();
        assertThat(json)
                .doesNotContain("email")
                .doesNotContain("username")
                .doesNotContain("resettoken")
                .doesNotContain("passwordhash");
    }

    @Test
    void emitPasswordResetCompletedLinksToParentUserLifecycle() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID resetId = UUID.randomUUID();

        emitter.emitPasswordResetCompleted(orgId, userId, resetId);

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.idempotencyKey()).isEqualTo("auth:password_reset:" + resetId + ":COMPLETED:FINAL");
        assertThat(event.processDefCode()).isEqualTo("PASSWORD_RESET_LIFECYCLE");
        assertThat(event.externalId()).isEqualTo(resetId.toString());
        assertThat(event.parentProcessDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(event.parentExternalId()).isEqualTo(userId.toString());
        assertThat(event.stepKey()).isEqualTo("COMPLETED");
        assertThat(event.action()).isEqualTo("COMPLETE");
        assertThat(event.status()).isEqualTo("COMPLETED");
    }

    @Test
    void emitPasswordResetExpiredOrFailedLinksToParentUserLifecycle() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID resetExpiredId = UUID.randomUUID();
        UUID resetFailedId = UUID.randomUUID();

        emitter.emitPasswordResetExpiredOrFailed(orgId, userId, resetExpiredId, true, "LINK_TIMEOUT");
        emitter.emitPasswordResetExpiredOrFailed(orgId, userId, resetFailedId, false, "POLICY_REJECTED");

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient, org.mockito.Mockito.times(2)).emitProcessHop(eq(orgId), captor.capture());

        List<ProcessHopEvent> events = captor.getAllValues();
        ProcessHopEvent expiredEvent = events.get(0);
        assertThat(expiredEvent.idempotencyKey()).isEqualTo("auth:password_reset:" + resetExpiredId + ":EXPIRED:FINAL");
        assertThat(expiredEvent.processDefCode()).isEqualTo("PASSWORD_RESET_LIFECYCLE");
        assertThat(expiredEvent.parentProcessDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(expiredEvent.parentExternalId()).isEqualTo(userId.toString());
        assertThat(expiredEvent.stepKey()).isEqualTo("EXPIRED");
        assertThat(expiredEvent.payload().why().reasonCode()).isEqualTo("LINK_TIMEOUT");

        ProcessHopEvent failedEvent = events.get(1);
        assertThat(failedEvent.idempotencyKey()).isEqualTo("auth:password_reset:" + resetFailedId + ":FAILED:FINAL");
        assertThat(failedEvent.processDefCode()).isEqualTo("PASSWORD_RESET_LIFECYCLE");
        assertThat(failedEvent.parentProcessDefCode()).isEqualTo("USER_LIFECYCLE");
        assertThat(failedEvent.parentExternalId()).isEqualTo(userId.toString());
        assertThat(failedEvent.stepKey()).isEqualTo("FAILED");
        assertThat(failedEvent.payload().why().reasonCode()).isEqualTo("POLICY_REJECTED");
    }

    @Test
    void clientPostsToInternalEndpointsWithRequiredHeaders() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://tracker-service:8082");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder.build(), "internal-secret", true, Runnable::run);

        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Service-Key", "internal-secret"))
                .andExpect(header("X-Org-Id", orgId.toString()))
                .andRespond(withAccepted().contentType(MediaType.APPLICATION_JSON));

        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/audit"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Internal-Service-Key", "internal-secret"))
                .andExpect(header("X-Org-Id", orgId.toString()))
                .andRespond(withAccepted().contentType(MediaType.APPLICATION_JSON));

        AuthTrackerEmitter localEmitter = new AuthTrackerEmitter(client);
        localEmitter.emitUserCreated(orgId, userId, userId, true, List.of(), "INVITE");
        localEmitter.emitGroupAudit(orgId, userId, "GROUP_CREATED", UUID.randomUUID(), null, Map.of("isActive", true));

        server.verify();
    }

    @Test
    void clientSwallowsServerErrorsAndNeverThrows() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://tracker-service:8082");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder.build(), "internal-secret", true, Runnable::run);

        UUID orgId = UUID.randomUUID();
        server.expect(requestTo("http://tracker-service:8082/api/internal/ingest/audit"))
                .andRespond(withServerError());

        AuthTrackerEmitter localEmitter = new AuthTrackerEmitter(client);
        assertThatCode(() -> localEmitter.emitAccountLocked(orgId, UUID.randomUUID(), 5, 1))
                .doesNotThrowAnyException();

        server.verify();
    }

    @Test
    void clientSkipsHttpCallsWhenDisabled() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://tracker-service:8082");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder.build(), "internal-secret", false, Runnable::run);

        boolean sent = client.emitAuditEvent(UUID.randomUUID(), null);
        assertThat(sent).isFalse();
        server.verify();
    }
}
