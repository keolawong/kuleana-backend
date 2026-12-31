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
    void emitUserGroupsUpdatedRollsUpAddedAndRemovedIds() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID added = UUID.randomUUID();
        UUID removed = UUID.randomUUID();

        emitter.emitUserGroupsUpdated(orgId, userId, actorId, List.of(added), List.of(removed), List.of(added));

        ArgumentCaptor<ProcessHopEvent> captor = ArgumentCaptor.forClass(ProcessHopEvent.class);
        verify(mockClient).emitProcessHop(eq(orgId), captor.capture());

        ProcessHopEvent event = captor.getValue();
        assertThat(event.stepKey()).isEqualTo("GROUPS_UPDATED");
        assertThat(event.idempotencyKey()).startsWith("auth:user:" + userId + ":GROUPS_UPDATED:");
        assertThat(event.payload().delta().before()).containsKey("removedGroupIds");
        assertThat(event.payload().delta().after()).containsKey("addedGroupIds");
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
