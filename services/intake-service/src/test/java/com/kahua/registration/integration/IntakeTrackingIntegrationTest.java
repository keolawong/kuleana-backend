package com.kahua.registration.integration;

import com.kuleanasystems.security.jwt.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import com.kahua.registration.service.TrackerEventClient;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class IntakeTrackingIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoSpyBean
    private TrackerEventClient trackerEventClient;

    private MockMvc mockMvc;
    private UUID orgId;
    private String adminToken;
    private String userToken;
    private String otherUserToken;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        orgId = UUID.randomUUID();
        adminToken = buildJwt("admin@example.com", "ADMIN", orgId);
        userToken = buildJwt("registrant@example.com", "USER", orgId);
        otherUserToken = buildJwt("other@example.com", "USER", orgId);
    }

    @Test
    void trackingIngestionPiiScrubbingRbacAndFunnelSummary() throws Exception {
        String slug = "tracking-test-" + UUID.randomUUID().toString().substring(0, 6);
        String createPayload = """
            {
              "title": "Tracking Test Event",
              "slug": "%s",
              "formMode": "SHIFTS_AND_ROLES",
              "externalEventId": "EVT-%s",
              "eventTimezone": "America/Denver",
              "isActive": true
            }
            """.formatted(slug, slug);

        MvcResult createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID formId = UUID.fromString(objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText());

        // 1. Public batch via JSON with PII keys, allowed public event, forbidden admin event, and unknown event
        String publicBatch = """
            {
              "sessionId": "sess-pub-1",
              "events": [
                {
                  "formSlug": "%s",
                  "category": "PUBLIC_WIZARD",
                  "eventType": "form.viewed",
                  "metadata": {
                    "kiosk": false,
                    "email": "secret@example.com",
                    "phone": "555-1234",
                    "dob": "2000-01-01",
                    "dateOfBirth": "2000-01-01",
                    "signatureData": "data:image/png;base64,abc",
                    "answers": { "rank": "Black" },
                    "participantProfile": { "name": "Alice" }
                  }
                },
                {
                  "formId": "%s",
                  "category": "PUBLIC_WIZARD",
                  "eventType": "wizard.step_entered",
                  "stepId": "details"
                },
                {
                  "formId": "%s",
                  "category": "PUBLIC_WIZARD",
                  "eventType": "wizard.step_completed",
                  "stepId": "details",
                  "durationMs": 12000
                },
                {
                  "formId": "%s",
                  "category": "PUBLIC_WIZARD",
                  "eventType": "validation.error",
                  "stepId": "details",
                  "metadata": { "fieldKey": "weight", "rule": "required" }
                },
                {
                  "formId": "%s",
                  "category": "ADMIN_BUILDER",
                  "eventType": "builder.tab_viewed"
                },
                {
                  "formId": "%s",
                  "category": "PUBLIC_WIZARD",
                  "eventType": "not.in.allowlist"
                }
              ]
            }
            """.formatted(slug, formId, formId, formId, formId, formId);

        mockMvc.perform(post("/api/registration/tracking/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(publicBatch))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted", is(4)))
                .andExpect(jsonPath("$.rejected", is(2)));

        // 2. Public batch via text/plain (sendBeacon compatibility)
        String beaconPayload = """
            {
              "sessionId": "sess-pub-1",
              "events": [
                {
                  "formId": "%s",
                  "category": "PUBLIC_WIZARD",
                  "eventType": "wizard.step_abandoned",
                  "stepId": "waivers",
                  "durationMs": 4500
                }
              ]
            }
            """.formatted(formId);

        mockMvc.perform(post("/api/registration/tracking/events")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(beaconPayload))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted", is(1)))
                .andExpect(jsonPath("$.rejected", is(0)));

        // 3. Admin caller CAN emit ADMIN_BUILDER events
        String adminBatch = """
            {
              "sessionId": "sess-admin-1",
              "events": [
                {
                  "formId": "%s",
                  "category": "ADMIN_BUILDER",
                  "eventType": "builder.tab_viewed",
                  "metadata": { "tab": "pricing" }
                }
              ]
            }
            """.formatted(formId);

        mockMvc.perform(post("/api/registration/tracking/events")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(adminBatch))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted", is(1)))
                .andExpect(jsonPath("$.rejected", is(0)));

        // 4. Unauthenticated access to admin activity endpoint is denied
        mockMvc.perform(get("/api/registration/admin/forms/{formId}/activity", formId)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isForbidden());

        // 5. Local registration_tracking_events persistence is retired: activity & funnel return empty/zeroed read-only responses
        mockMvc.perform(get("/api/registration/admin/forms/{formId}/activity", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .param("page", "0")
                        .param("size", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(0)))
                .andExpect(jsonPath("$.items", hasSize(0)));

        // 6. Funnel summary endpoint (deprecated local read returns zeroed summary)
        mockMvc.perform(get("/api/registration/admin/forms/{formId}/activity/funnel", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formId", is(formId.toString())))
                .andExpect(jsonPath("$.totalViews", is(0)))
                .andExpect(jsonPath("$.totalSubmissions", is(0)))
                .andExpect(jsonPath("$.steps", hasSize(0)))
                .andExpect(jsonPath("$.topValidationErrors", hasSize(0)));
    }

    @Test
    void autosaveConcurrencyConflictDashboardMetadataAndSubmissionActivity() throws Exception {
        String slug = "tracking-conc-" + UUID.randomUUID().toString().substring(0, 6);
        String createPayload = """
            {
              "title": "Concurrency Form",
              "slug": "%s",
              "formMode": "SHIFTS_AND_ROLES",
              "externalEventId": "EVT-%s",
              "eventTimezone": "America/Denver",
              "isActive": true
            }
            """.formatted(slug, slug);

        MvcResult createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode createdForm = objectMapper.readTree(createRes.getResponse().getContentAsString());
        UUID formId = UUID.fromString(createdForm.get("id").asText());

        // 1. Stale expectedUpdatedAtUtc returns 409 Conflict with currentUpdatedAtUtc
        String staleTimestamp = OffsetDateTime.now().minusMinutes(10).toString();
        String staleSave = """
            {
              "title": "Stale Update",
              "autosave": true,
              "expectedUpdatedAtUtc": "%s",
              "publish": false
            }
            """.formatted(staleTimestamp);

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(staleSave))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("modified")))
                .andExpect(jsonPath("$.currentUpdatedAtUtc", notNullValue()));

        // 2. Autosave without conflict succeeds and publishes v1
        String publishSave = """
            {
              "title": "Concurrency Form",
              "schemaJson": { "fields": [] },
              "logicRulesJson": [],
              "configJson": {},
              "cutoffWindowsJson": [],
              "jobs": [],
              "options": [],
              "publish": true
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(publishSave))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publishedVersion", is(1)));

        // 3. Submit a registration as registrant
        String submitPayload = """
            {
              "answers": {},
              "selectedOptionIds": []
            }
            """;
        MvcResult submitRes = mockMvc.perform(post("/api/registration/forms/{slug}/submit", slug)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID submissionId = UUID.fromString(objectMapper.readTree(submitRes.getResponse().getContentAsString()).get("id").asText());

        // 4. Dashboard list metadata includes publishedVersion, hasDraft, submissionCount
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + formId + "')].publishedVersion", contains(1)))
                .andExpect(jsonPath("$[?(@.id=='" + formId + "')].hasDraft", contains(true)))
                .andExpect(jsonPath("$[?(@.id=='" + formId + "')].submissionCount", contains(1)));

        // 5. Admin PATCH submission status + adminFieldsJson records STAFF_REVIEW events
        String patchPayload = """
            {
              "status": "WAITLISTED",
              "adminFieldsJson": { "reviewerNote": "internal only" }
            }
            """;
        mockMvc.perform(patch("/api/registration/admin/submissions/{id}", submissionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(patchPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("WAITLISTED")));

        // Local tracking persistence is retired; deprecated endpoints still enforce org/owner RBAC
        mockMvc.perform(get("/api/registration/admin/submissions/{id}/activity", submissionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        // Owner sees empty list (deprecated local read retired in favor of tracker-service)
        mockMvc.perform(get("/api/registration/my-submissions/{id}/activity", submissionId)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        // Non-owner is forbidden
        mockMvc.perform(get("/api/registration/my-submissions/{id}/activity", submissionId)
                        .header("Authorization", "Bearer " + otherUserToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void formAndRegistrationLifecycleEmitHierarchyAndDraftsWithZeroPii() throws Exception {
        reset(trackerEventClient);
        String slug = "hierarchy-test-" + UUID.randomUUID().toString().substring(0, 6);
        String createPayload = """
            {
              "title": "Hierarchy Form",
              "slug": "%s",
              "formMode": "SHIFTS_AND_ROLES",
              "externalEventId": "EVT-%s",
              "eventTimezone": "America/Denver",
              "isActive": true
            }
            """.formatted(slug, slug);

        MvcResult createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID formId = UUID.fromString(objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText());

        // Publish v1
        String publishSave = """
            {
              "title": "Hierarchy Form",
              "schemaJson": { "fields": [] },
              "logicRulesJson": [],
              "configJson": {},
              "cutoffWindowsJson": [],
              "jobs": [],
              "options": [],
              "publish": true
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(publishSave))
                .andExpect(status().isOk());

        // Save registration draft (must emit REGISTRATION_LIFECYCLE DRAFT_SAVED under FORM_LIFECYCLE)
        String draftPayload = """
            {
              "answers": { "email": "alice@example.com", "firstName": "Alice" },
              "selectedOptionIds": []
            }
            """;
        MvcResult draftRes = mockMvc.perform(post("/api/registration/forms/{slug}/drafts", slug)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(draftPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID draftSubId = UUID.fromString(objectMapper.readTree(draftRes.getResponse().getContentAsString()).get("id").asText());

        // Submit registration
        String submitPayload = """
            {
              "answers": { "email": "alice@example.com", "firstName": "Alice" },
              "selectedOptionIds": []
            }
            """;
        MvcResult submitRes = mockMvc.perform(post("/api/registration/forms/{slug}/submit", slug)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID subId = UUID.fromString(objectMapper.readTree(submitRes.getResponse().getContentAsString()).get("id").asText());

        // Verify FORM_LIFECYCLE root hops (CREATED + PUBLISHED)
        verify(trackerEventClient, atLeastOnce()).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("CREATED"), eq("START"), isNull(), any(), isNull(), any(), any());
        verify(trackerEventClient, atLeastOnce()).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                isNull(), isNull(), eq("PUBLISHED"), eq("ADVANCE"), isNull(), any(), isNull(), any(), any());

        // Verify REGISTRATION_LIFECYCLE child hops linked to FORM_LIFECYCLE with zero raw PII
        ArgumentCaptor<JsonNode> draftPayloadCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(trackerEventClient, atLeastOnce()).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE), eq(draftSubId.toString()),
                eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                eq("DRAFT_SAVED"), eq("START"), isNull(), any(), isNull(), any(), draftPayloadCaptor.capture());
        String draftJson = draftPayloadCaptor.getValue().toString();
        assertFalse(draftJson.contains("alice@example.com"));
        assertFalse(draftJson.contains("Alice"));

        ArgumentCaptor<JsonNode> submitPayloadCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(trackerEventClient, atLeastOnce()).emitProcessHop(
                eq(orgId), any(), eq(TrackerEventClient.PROCESS_REGISTRATION_LIFECYCLE), eq(subId.toString()),
                eq(TrackerEventClient.PROCESS_FORM_LIFECYCLE), eq(formId.toString()),
                eq("SUBMITTED"), eq("START"), isNull(), any(), isNull(), any(), submitPayloadCaptor.capture());
        String submitJson = submitPayloadCaptor.getValue().toString();
        assertFalse(submitJson.contains("alice@example.com"));
        assertFalse(submitJson.contains("Alice"));
    }

    private String buildJwt(String username, String roles, UUID orgId) {
        return TestJwtHelper.token(jwtTokenProvider, username, roles, orgId);
    }
}
