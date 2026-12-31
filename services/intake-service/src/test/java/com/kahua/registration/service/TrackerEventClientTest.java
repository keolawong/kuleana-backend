package com.kahua.registration.service;

import com.kahua.registration.entity.TrackingCategory;
import com.kahua.registration.repository.RegistrationFormRepository;
import com.kahua.registration.repository.RegistrationSubmissionRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TrackerEventClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void emitsProcessHopWithAuthHeadersCanonicalPayloadAndZeroPii() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder, objectMapper, Runnable::run);
        client.configure("http://tracker-test:8082", "svc-key-123", true);

        UUID orgId = UUID.randomUUID();
        UUID submissionId = UUID.randomUUID();
        UUID formVersionId = UUID.randomUUID();
        String idempotencyKey = TrackerEventClient.registrationHopIdempotencyKey(submissionId, "SUBMITTED", formVersionId.toString());

        ObjectNode afterWithPii = objectMapper.createObjectNode();
        afterWithPii.put("status", "SUBMITTED");
        afterWithPii.put("email", "alice@example.com");
        afterWithPii.put("firstName", "Alice");
        afterWithPii.put("lastName", "Smith");
        afterWithPii.put("phone", "555-0100");
        afterWithPii.put("dob", "2000-01-01");
        afterWithPii.put("signatureData", "data:image/png;base64,secret");
        afterWithPii.put("guardian", "Bob Smith");
        afterWithPii.put("notes", "private note");
        afterWithPii.putObject("answers").put("shirtSize", "M");
        afterWithPii.putObject("participantProfile").put("name", "Alice Smith");

        ObjectNode payload = client.buildCanonicalPayload(
                "user-uuid-1",
                "USER",
                List.of("REGISTRANT"),
                "REGISTRATION_SUBMISSION",
                submissionId.toString(),
                "Registration submitted",
                OffsetDateTime.parse("2026-12-31T02:10:34Z"),
                List.of("status"),
                null,
                afterWithPii,
                "SUBMIT",
                "corr-1",
                null,
                Map.of(
                        "formVersionId", formVersionId.toString(),
                        "esignSha256", "abc123sha256",
                        "email", "should-be-stripped@example.com"
                ));

        server.expect(once(), requestTo("http://tracker-test:8082/api/internal/ingest/events"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header("X-Internal-Service-Key", "svc-key-123"))
                .andExpect(header("X-Org-Id", orgId.toString()))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().string(containsString("REGISTRATION_LIFECYCLE")))
                .andExpect(content().string(containsString("\"parentProcessDefCode\":\"FORM_LIFECYCLE\"")))
                .andExpect(content().string(containsString("\"parentExternalId\":\"form-parent-1\"")))
                .andExpect(content().string(containsString("abc123sha256")))
                .andExpect(content().string(containsString(formVersionId.toString())))
                .andRespond(withSuccess("{\"acceptedCount\":1}", MediaType.APPLICATION_JSON));

        client.emitProcessHop(
                orgId,
                idempotencyKey,
                TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE,
                submissionId.toString(),
                TrackerEventClient.PROCESS_FORM_LIFECYCLE,
                "form-parent-1",
                "SUBMITTED",
                "START",
                "SUBMITTED",
                "user-uuid-1",
                null,
                OffsetDateTime.parse("2026-12-31T02:10:34Z"),
                payload);

        server.verify();

        // Verify canonical structure and zero PII in built payload
        assertEquals("intake-service", payload.path("what").path("sourceService").asText());
        assertEquals("abc123sha256", payload.path("what").path("esignSha256").asText());
        assertFalse(payload.path("what").has("email"));
        JsonNode deltaAfter = payload.path("delta").path("after");
        assertEquals("SUBMITTED", deltaAfter.path("status").asText());
        assertFalse(deltaAfter.has("email"));
        assertFalse(deltaAfter.has("firstName"));
        assertFalse(deltaAfter.has("lastName"));
        assertFalse(deltaAfter.has("phone"));
        assertFalse(deltaAfter.has("dob"));
        assertFalse(deltaAfter.has("signatureData"));
        assertFalse(deltaAfter.has("guardian"));
        assertFalse(deltaAfter.has("notes"));
        assertFalse(deltaAfter.has("answers"));
        assertFalse(deltaAfter.has("participantProfile"));
        assertEquals("intake:registration:" + submissionId + ":SUBMITTED:" + formVersionId, idempotencyKey);
    }

    @Test
    void emitsAuditEventToInternalAuditEndpointWithZeroPii() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder, objectMapper, Runnable::run);
        client.configure("http://tracker-test:8082", "svc-key-123", true);

        UUID orgId = UUID.randomUUID();
        UUID formId = UUID.randomUUID();
        String key = TrackerEventClient.auditIdempotencyKey("REGISTRATION_FORM", formId.toString(), "FORM_PUBLISHED", "evt-1");

        ObjectNode meta = objectMapper.createObjectNode();
        meta.put("version", 2);
        meta.put("email", "admin@example.com");

        server.expect(once(), requestTo("http://tracker-test:8082/api/internal/ingest/audit"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header("X-Internal-Service-Key", "svc-key-123"))
                .andExpect(header("X-Org-Id", orgId.toString()))
                .andExpect(content().string(containsString("FORM_PUBLISHED")))
                .andExpect(content().string(containsString("\"version\":2")))
                .andRespond(withSuccess("{\"status\":\"RECORDED\"}", MediaType.APPLICATION_JSON));

        client.emitAuditEvent(
                orgId,
                key,
                "FORM_PUBLISHED",
                "REGISTRATION_FORM",
                formId.toString(),
                "admin-uuid-1",
                "USER",
                List.of("ADMIN"),
                "SUCCESS",
                "FORM_PUBLISHED",
                null,
                null,
                null,
                meta,
                OffsetDateTime.now());

        server.verify();
    }

    @Test
    void neverThrowsWhenTrackerServiceIsUnreachable() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder, objectMapper, Runnable::run);
        client.configure("http://tracker-test:8082", "svc-key-123", true);

        server.expect(once(), requestTo("http://tracker-test:8082/api/internal/ingest/events"))
                .andRespond(withServerError());

        assertDoesNotThrow(() -> client.emitProcessHop(
                UUID.randomUUID(),
                "intake:registration:sub-1:SUBMITTED:1",
                TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE,
                "sub-1",
                "SUBMITTED",
                "START",
                "SUBMITTED",
                "user-1",
                null,
                OffsetDateTime.now(),
                objectMapper.createObjectNode()));

        server.verify();
    }

    @Test
    void doesNotCallTrackerWhenDisabled() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TrackerEventClient client = new TrackerEventClient(builder, objectMapper, Runnable::run);
        client.configure("http://tracker-test:8082", "svc-key-123", false);

        client.emitAuditEvent(
                UUID.randomUUID(),
                "intake:audit:REGISTRATION_FORM:f1:FORM_PUBLISHED:1",
                "FORM_PUBLISHED",
                "REGISTRATION_FORM",
                "f1",
                "admin-1",
                "USER",
                List.of("ADMIN"),
                "SUCCESS",
                "FORM_PUBLISHED",
                null,
                null,
                null,
                null,
                OffsetDateTime.now());

        server.verify();
    }

    @Test
    void intakeTrackingServiceRoutesFormAndRegistrationLifecycleIncludingDrafts() {
        RegistrationFormRepository formRepo = mock(RegistrationFormRepository.class);
        RegistrationSubmissionRepository subRepo = mock(RegistrationSubmissionRepository.class);
        TrackerEventClient spyClient = spy(new TrackerEventClient(RestClient.builder(), objectMapper, Runnable::run));
        spyClient.configure("http://tracker-test:8082", "key", false);

        IntakeTrackingService trackingService = new IntakeTrackingService(formRepo, subRepo, spyClient, objectMapper);

        UUID orgId = UUID.randomUUID();
        UUID formId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();

        // Drafts are NOW emitted as zero-PII lifecycle hops (FORM_LIFECYCLE + REGISTRATION_LIFECYCLE)
        trackingService.recordAdminEvent(orgId, formId, versionId, "form.created", "FORM", formId.toString(),
                null, null, null);
        trackingService.recordAdminEvent(orgId, formId, versionId, "form.draft_saved", "FORM", formId.toString(),
                null, null, null);
        trackingService.recordServerEvent(orgId, formId, versionId, subId,
                TrackingCategory.SUBMISSION_LIFECYCLE, "draft.saved", "SUBMISSION", subId.toString(),
                "user-1", "REGISTRANT", null, null, null);

        verify(spyClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("CREATED"), eq("START"), isNull(), any(), isNull(), any(), any());
        verify(spyClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("DRAFT_SAVED"), eq("ADVANCE"), isNull(), any(), isNull(), any(), any());
        verify(spyClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE), eq(subId.toString()),
                eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                eq("DRAFT_SAVED"), eq("START"), isNull(), eq("user-1"), isNull(), any(), any());

        // Policy-approved audit events + FORM_LIFECYCLE hops
        trackingService.recordAdminEvent(orgId, formId, versionId, "form.published", "FORM", formId.toString(), null, null, null);
        trackingService.recordAdminEvent(orgId, formId, null, "agreement.created", "AGREEMENT", "agr-1", null, null, null);
        trackingService.recordAdminEvent(orgId, formId, versionId, "fee.created", "FEE", "fee-1", null, null, null);
        trackingService.recordAdminEvent(orgId, formId, versionId, "form.archived", "FORM", formId.toString(), null, null, null);

        verify(spyClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("PUBLISHED"), eq("ADVANCE"), isNull(), any(), isNull(), any(), any());
        verify(spyClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("AGREEMENT_UPDATED"), eq("ADVANCE"), isNull(), any(), isNull(), any(), any());
        verify(spyClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("PRICING_UPDATED"), eq("ADVANCE"), isNull(), any(), isNull(), any(), any());
        verify(spyClient).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("ARCHIVED"), eq("COMPLETE"), eq("COMPLETED"), any(), isNull(), any(), any());

        verify(spyClient).emitAuditEvent(eq(orgId), any(), eq("FORM_PUBLISHED"), eq("REGISTRATION_FORM"), eq(formId.toString()),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(spyClient).emitAuditEvent(eq(orgId), any(), eq("AGREEMENT_VERSIONED"), eq("AGREEMENT_TEMPLATE"), eq("agr-1"),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(spyClient).emitAuditEvent(eq(orgId), any(), eq("PRICING_CONFIG_SAVED"), eq("FORM_PRICING"), eq(formId.toString()),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        // Policy-approved lifecycle hops linked under FORM_LIFECYCLE
        ObjectNode submitMeta = objectMapper.createObjectNode();
        submitMeta.put("esignSha256", "deadbeef");
        submitMeta.put("formVersionId", versionId.toString());
        trackingService.recordServerEvent(orgId, formId, versionId, subId,
                TrackingCategory.SUBMISSION_LIFECYCLE, "submission.submitted", "SUBMISSION", subId.toString(),
                "user-1", "REGISTRANT", null, null, submitMeta);

        ArgumentCaptor<JsonNode> payloadCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(spyClient).emitProcessHop(
                eq(orgId),
                any(),
                eq(TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE),
                eq(subId.toString()),
                eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE),
                eq(formId.toString()),
                eq("SUBMITTED"),
                eq("START"),
                any(),
                eq("user-1"),
                any(),
                any(),
                payloadCaptor.capture());
        assertEquals("deadbeef", payloadCaptor.getValue().path("what").path("esignSha256").asText());
        assertEquals(versionId.toString(), payloadCaptor.getValue().path("what").path("formVersionId").asText());
    }
}
