package com.kahua.registration.integration;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.security.Key;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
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

        // 5. Admin reads activity and confirms PII was scrubbed + form.created auto-recorded
        MvcResult activityRes = mockMvc.perform(get("/api/registration/admin/forms/{formId}/activity", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .param("page", "0")
                        .param("size", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", greaterThanOrEqualTo(7)))
                .andReturn();

        JsonNode items = objectMapper.readTree(activityRes.getResponse().getContentAsString()).get("items");
        boolean foundFormCreated = false;
        boolean foundScrubbedView = false;
        for (JsonNode item : items) {
            if ("form.created".equals(item.get("eventType").asText())) {
                foundFormCreated = true;
                assertEquals("SERVER", item.get("source").asText());
            }
            if ("form.viewed".equals(item.get("eventType").asText())) {
                foundScrubbedView = true;
                JsonNode meta = item.get("metadata");
                assertFalse(meta.has("email"));
                assertFalse(meta.has("phone"));
                assertFalse(meta.has("dob"));
                assertFalse(meta.has("dateOfBirth"));
                assertFalse(meta.has("signatureData"));
                assertFalse(meta.has("answers"));
                assertFalse(meta.has("participantProfile"));
                assertEquals(false, meta.get("kiosk").asBoolean());
            }
        }
        assertTrue(foundFormCreated, "Expected server auto-recorded form.created event");
        assertTrue(foundScrubbedView, "Expected scrubbed form.viewed event");

        // 6. Funnel summary endpoint
        mockMvc.perform(get("/api/registration/admin/forms/{formId}/activity/funnel", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formId", is(formId.toString())))
                .andExpect(jsonPath("$.totalViews", is(1)))
                .andExpect(jsonPath("$.totalSubmissions", is(0)))
                .andExpect(jsonPath("$.steps[?(@.stepId=='details')].enteredCount", contains(1)))
                .andExpect(jsonPath("$.steps[?(@.stepId=='details')].completedCount", contains(1)))
                .andExpect(jsonPath("$.steps[?(@.stepId=='details')].avgDurationMs", contains(12000)))
                .andExpect(jsonPath("$.steps[?(@.stepId=='waivers')].abandonedCount", contains(1)))
                .andExpect(jsonPath("$.topValidationErrors[0].fieldKey", is("weight")))
                .andExpect(jsonPath("$.topValidationErrors[0].rule", is("required")))
                .andExpect(jsonPath("$.topValidationErrors[0].count", is(1)));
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

        // Admin sees both SUBMISSION_LIFECYCLE and STAFF_REVIEW events
        mockMvc.perform(get("/api/registration/admin/submissions/{id}/activity", submissionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].eventType", hasItems("submission.submitted", "submission.status_changed", "submission.admin_fields_updated")));

        // Owner sees registrant-safe subset ONLY (no STAFF_REVIEW / ADMIN_BUILDER events)
        mockMvc.perform(get("/api/registration/my-submissions/{id}/activity", submissionId)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].eventType", hasItem("submission.submitted")))
                .andExpect(jsonPath("$[*].category", not(hasItem("STAFF_REVIEW"))))
                .andExpect(jsonPath("$[*].category", not(hasItem("ADMIN_BUILDER"))));

        // Non-owner is forbidden
        mockMvc.perform(get("/api/registration/my-submissions/{id}/activity", submissionId)
                        .header("Authorization", "Bearer " + otherUserToken))
                .andExpect(status().isForbidden());
    }

    private String buildJwt(String username, String roles, UUID orgId) {
        long now = System.currentTimeMillis();
        Key key = Keys.hmacShaKeyFor("your-256-bit-secret-your-256-bit-secret".getBytes());
        return Jwts.builder()
                .setSubject(username)
                .claim("roles", roles)
                .claim("orgIds", orgId.toString())
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + 3600_000))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }
}
