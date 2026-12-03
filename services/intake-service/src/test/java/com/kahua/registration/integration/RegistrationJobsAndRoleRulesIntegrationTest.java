package com.kahua.registration.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.kahua.registration.entity.*;
import com.kahua.registration.repository.*;
import com.kahua.registration.service.EsignAgreementService;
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

import java.security.Key;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class RegistrationJobsAndRoleRulesIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AgreementTemplateRepository agreementTemplateRepository;

    @Autowired
    private RegistrationUserRoleRepository userRoleRepository;

    @Autowired
    private EsignAgreementService esignAgreementService;

    private MockMvc mockMvc;
    private UUID orgId;
    private String adminToken;
    private String userAToken;
    private AgreementTemplate waiverTemplate;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();

        orgId = UUID.randomUUID();
        adminToken = buildJwt("admin@example.com", "ADMIN", orgId);
        userAToken = buildJwt("maya@example.com", "USER", orgId);

        String bodyHtml = "<p>Standard waiver.</p>";
        waiverTemplate = agreementTemplateRepository.save(AgreementTemplate.builder()
                .orgId(orgId)
                .templateKey("waiver-jobs-test")
                .version(1)
                .type("LIABILITY")
                .ageRule("ALL_AGES")
                .requirementMode("REQUIRED")
                .title("Waiver")
                .summaryBulletsJson(objectMapper.readTree("[\"Safety first\"]"))
                .bodyHtml(bodyHtml)
                .contentHash(esignAgreementService.sha256Hex(bodyHtml))
                .isActive(true)
                .build());
    }

    @Test
    void shiftStartTimeAndEndTimePersistenceAndRetrieval() throws Exception {
        UUID formId = createForm("shift-times-2026", "Shift Times Event", "EVT-SHIFT-1");

        String savePayload = """
            {
              "title": "Shift Times Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {"id": "shirtSize", "label": "Shirt Size", "type": "select", "required": false}
                ]
              },
              "logicRulesJson": [],
              "configJson": {"eventStartDate": "2026-10-03"},
              "cutoffWindowsJson": [],
              "jobs": [
                {
                  "title": "Gate Check-In",
                  "description": "Scan passes at the main gate",
                  "location": "North Gate",
                  "requirements": "Must stand for 4 hours",
                  "sortOrder": 0,
                  "shifts": [
                    {
                      "optionType": "SHIFT_POSITION",
                      "shiftName": "Morning Gate Shift",
                      "startTime": "2026-10-03T06:00:00",
                      "endTime": "2026-10-03T10:00:00",
                      "feeCents": 1500,
                      "location": "North Gate Booth A",
                      "requirements": "Arrive 15 mins early",
                      "maxCapacity": 10
                    }
                  ]
                }
              ]
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(savePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].shifts[0].shiftName").value("Morning Gate Shift"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].startTime").value("2026-10-03T06:00:00"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].endTime").value("2026-10-03T10:00:00"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].feeCents").value(1500))
                .andExpect(jsonPath("$.options[0].startTime").value("2026-10-03T06:00:00"))
                .andExpect(jsonPath("$.options[0].endTime").value("2026-10-03T10:00:00"));

        // Verify admin GET and public GET both return persisted startTime/endTime
        mockMvc.perform(get("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].shifts[0].startTime").value("2026-10-03T06:00:00"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].endTime").value("2026-10-03T10:00:00"));

        mockMvc.perform(get("/api/registration/forms/{slug}", "shift-times-2026"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].shifts[0].startTime").value("2026-10-03T06:00:00"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].endTime").value("2026-10-03T10:00:00"))
                .andExpect(jsonPath("$.options[0].startTime").value("2026-10-03T06:00:00"))
                .andExpect(jsonPath("$.options[0].endTime").value("2026-10-03T10:00:00"));
    }

    @Test
    void jobMinAgeMaxAgePersistenceValidationAndSubmissionEnforcement() throws Exception {
        UUID formId = createForm("job-age-limits-2026", "Job Age Limits Event", "EVT-AGE-1");

        // 1. Invalid minAge > maxAge rejected with 400
        String invalidAgePayload = """
            {
              "title": "Job Age Limits Event",
              "publish": true,
              "schemaJson": {"fields": []},
              "jobs": [
                {
                  "title": "Invalid Age Job",
                  "minAge": 25,
                  "maxAge": 18,
                  "shifts": []
                }
              ]
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidAgePayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("minAge cannot be greater than maxAge")));

        // 2. Valid minAge=18, maxAge=65 persisted and returned
        String validAgePayload = """
            {
              "title": "Job Age Limits Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {"id": "dob", "label": "Date of Birth", "type": "date", "category": "DATE_OF_BIRTH", "required": true}
                ]
              },
              "logicRulesJson": [],
              "configJson": {"eventStartDate": "2026-10-03", "ageCutoffStrategy": "EVENT_START_DATE", "maxPerAccount": 5},
              "cutoffWindowsJson": [],
              "jobs": [
                {
                  "title": "Safety Marshal",
                  "minAge": 18,
                  "maxAge": 65,
                  "shifts": [
                    {
                      "optionType": "SHIFT_POSITION",
                      "label": "Marshal Shift A",
                      "startTime": "2026-10-03T07:00:00",
                      "endTime": "2026-10-03T11:00:00",
                      "maxCapacity": 10
                    }
                  ]
                }
              ]
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validAgePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].minAge").value(18))
                .andExpect(jsonPath("$.jobs[0].maxAge").value(65));

        MvcResult publicRes = mockMvc.perform(get("/api/registration/forms/{slug}", "job-age-limits-2026"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].minAge").value(18))
                .andExpect(jsonPath("$.jobs[0].maxAge").value(65))
                .andReturn();

        UUID shiftId = UUID.fromString(
                objectMapper.readTree(publicRes.getResponse().getContentAsString())
                        .get("jobs").get(0).get("shifts").get(0).get("id").asText());

        // 3. Under-age submission (14 years old at 2026-10-03) -> 400 Bad Request
        mockMvc.perform(post("/api/registration/forms/{slug}/submit", "job-age-limits-2026")
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(buildSubmissionPayload("2012-01-01", shiftId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("at least 18")));

        // 4. Over-age submission (76 years old at 2026-10-03) -> 400 Bad Request
        mockMvc.perform(post("/api/registration/forms/{slug}/submit", "job-age-limits-2026")
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(buildSubmissionPayload("1950-01-01", shiftId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("at most 65")));

        // 5. Eligible age submission (31 years old at 2026-10-03) -> 201 Created
        mockMvc.perform(post("/api/registration/forms/{slug}/submit", "job-age-limits-2026")
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(buildSubmissionPayload("1995-01-01", shiftId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUBMITTED"));
    }

    @Test
    void questionAnswerRoleAssignmentAndFreeTextRejection() throws Exception {
        UUID formId = createForm("qa-roles-2026", "QA Roles Event", "EVT-QA-ROLES");

        UUID crewRoleId = createRole(formId, "CREW", "Flight Crew", false);
        UUID medicalRoleId = createRole(formId, "MEDICAL", "Medical Team", false);
        UUID existingRoleId = createRole(formId, "VIP", "VIP", false);

        // Pre-assign VIP role to maya@example.com to verify existing roles are preserved
        mockMvc.perform(put("/api/registration/admin/forms/{formId}/user-roles/{accountUserId}", formId, "maya@example.com")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("roleIds", List.of(existingRoleId)))))
                .andExpect(status().isOk());

        // 1. Free-text field with roleAssignments must be rejected (400 Bad Request)
        String invalidFreeTextPayload = """
            {
              "title": "QA Roles Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {
                    "id": "notes",
                    "label": "Notes",
                    "type": "text",
                    "roleAssignments": {"yes": ["CREW"]}
                  }
                ]
              }
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidFreeTextPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("non-free-text choice questions")));

        // 2. Choice field with roleAssignments succeeds and grants matched role on submit
        String validChoicePayload = """
            {
              "title": "QA Roles Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {
                    "id": "teamPreference",
                    "label": "Team Preference",
                    "type": "select",
                    "required": true,
                    "options": ["Crew", "Medical", "General"],
                    "roleAssignments": {
                      "Crew": ["CREW"],
                      "Medical": ["MEDICAL"]
                    }
                  }
                ]
              },
              "logicRulesJson": [],
              "configJson": {"eventStartDate": "2026-10-03", "maxPerAccount": 5},
              "cutoffWindowsJson": [],
              "jobs": []
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validChoicePayload))
                .andExpect(status().isOk());

        String submitPayload = """
            {
              "participantProfile": {"firstName": "Maya", "lastName": "Lin"},
              "answers": {"teamPreference": "Crew"},
              "selectedOptionIds": [],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p1",
                "participantName": "Maya Lin",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Maya Lin",
                "signatureData": "data:image/png;base64,abc"
              }]
            }
            """.formatted(waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/{slug}/submit", "qa-roles-2026")
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.activeRoles", hasItems("VIP", "CREW")))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("MEDICAL"))));

        List<RegistrationUserRole> userRoles = userRoleRepository
                .findWithRoleByOrgAndEventAndUser(orgId, "EVT-QA-ROLES", "maya@example.com");
        List<String> persistedCodes = userRoles.stream().map(ur -> ur.getRole().getCode()).toList();
        assertTrue(persistedCodes.contains("VIP"));
        assertTrue(persistedCodes.contains("CREW"));
        assertFalse(persistedCodes.contains("MEDICAL"));
        assertNotNull(crewRoleId);
        assertNotNull(medicalRoleId);
    }

    @Test
    void ageRoleAssignmentsValidationAndEvaluation() throws Exception {
        UUID formId = createForm("age-roles-2026", "Age Roles Event", "EVT-AGE-ROLES");

        createRole(formId, "AGE_GT_24", "Over 24", false);
        createRole(formId, "AGE_LT_25", "Under 25", false);
        createRole(formId, "AGE_EQ_25", "Exactly 25", false);
        createRole(formId, "AGE_GTE_25", "25 or older", false);
        createRole(formId, "AGE_LTE_24", "24 or younger", false);
        createRole(formId, "AGE_BETWEEN_20_30", "20 to 30", false);

        // 1. Reject ageRoleAssignments on non-DOB text field
        String nonDobTextPayload = """
            {
              "title": "Age Roles Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {
                    "id": "notes",
                    "label": "Notes",
                    "type": "text",
                    "ageRoleAssignments": [{"operator": "gte", "age": 18, "roleCodes": ["AGE_GTE_25"]}]
                  }
                ]
              }
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nonDobTextPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Date of Birth fields")));

        // 2. Reject ageRoleAssignments on regular non-DOB date field
        String nonDobDatePayload = """
            {
              "title": "Age Roles Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {
                    "id": "arrivalDate",
                    "label": "Arrival Date",
                    "type": "date",
                    "ageRoleAssignments": [{"operator": "gte", "age": 18, "roleCodes": ["AGE_GTE_25"]}]
                  }
                ]
              }
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nonDobDatePayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Date of Birth fields")));

        // 3. Reject invalid between range (minAge > maxAge)
        String invalidBetweenPayload = """
            {
              "title": "Age Roles Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {
                    "id": "dob",
                    "label": "Date of Birth",
                    "type": "date",
                    "category": "DOB",
                    "ageRoleAssignments": [{"operator": "between", "minAge": 30, "maxAge": 20, "roleCodes": ["AGE_BETWEEN_20_30"]}]
                  }
                ]
              }
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidBetweenPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("minAge <= maxAge")));

        // 4. Valid ageRoleAssignments covering gt, lt, eq, gte, lte, between
        String validPayload = """
            {
              "title": "Age Roles Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {
                    "id": "dob",
                    "label": "Date of Birth",
                    "type": "date",
                    "category": "DOB",
                    "required": true,
                    "ageRoleAssignments": [
                      {"operator": "gt", "age": 24, "roleCodes": ["AGE_GT_24"]},
                      {"operator": "lt", "age": 25, "roleCodes": ["AGE_LT_25"]},
                      {"operator": "eq", "age": 25, "roleCodes": ["AGE_EQ_25"]},
                      {"operator": "gte", "age": 25, "roleCodes": ["AGE_GTE_25"]},
                      {"operator": "lte", "age": 24, "roleCodes": ["AGE_LTE_24"]},
                      {"operator": "between", "minAge": 20, "maxAge": 30, "roleCodes": ["AGE_BETWEEN_20_30"]}
                    ]
                  }
                ]
              },
              "logicRulesJson": [],
              "configJson": {"eventStartDate": "2026-10-03", "ageCutoffStrategy": "EVENT_START_DATE", "maxPerAccount": 5},
              "cutoffWindowsJson": [],
              "jobs": []
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isOk());

        // DOB 2001-05-01 => age 25 on 2026-10-03
        String submitPayload = """
            {
              "participantProfile": {"firstName": "Maya", "lastName": "Lin"},
              "answers": {"dob": "2001-05-01"},
              "selectedOptionIds": [],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p1",
                "participantName": "Maya Lin",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Maya Lin",
                "signatureData": "data:image/png;base64,abc"
              }]
            }
            """.formatted(waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/{slug}/submit", "age-roles-2026")
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.activeRoles", hasItems("AGE_GT_24", "AGE_EQ_25", "AGE_GTE_25", "AGE_BETWEEN_20_30")))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("AGE_LT_25"))))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("AGE_LTE_24"))));

        List<RegistrationUserRole> userRoles = userRoleRepository
                .findWithRoleByOrgAndEventAndUser(orgId, "EVT-AGE-ROLES", "maya@example.com");
        List<String> persistedCodes = userRoles.stream().map(ur -> ur.getRole().getCode()).toList();
        assertTrue(persistedCodes.containsAll(List.of("AGE_GT_24", "AGE_EQ_25", "AGE_GTE_25", "AGE_BETWEEN_20_30")));
        assertFalse(persistedCodes.contains("AGE_LT_25"));
        assertFalse(persistedCodes.contains("AGE_LTE_24"));
    }

    @Test
    void liveRoleDeliveryConvergenceUpdateAndSwapRevalidation() throws Exception {
        UUID formId = createForm("live-roles-2026", "Live Roles Event", "EVT-LIVE-ROLES");

        createRole(formId, "DEFAULT_VOL", "Default Volunteer", true);
        createRole(formId, "CREW", "Flight Crew", false);
        createRole(formId, "PILOT_CREW", "Pilot Crew", false);
        createRole(formId, "MEDICAL", "Medical Team", false);
        UUID adminAssignedId = createRole(formId, "VIP", "VIP", false);

        // Pre-assign VIP role by admin so we verify updateSubmission preserves admin-assigned roles
        mockMvc.perform(put("/api/registration/admin/forms/{formId}/user-roles/{accountUserId}", formId, "maya@example.com")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("roleIds", List.of(adminAssignedId)))))
                .andExpect(status().isOk());

        String savePayload = """
            {
              "title": "Live Roles Event",
              "publish": true,
              "schemaJson": {
                "fields": [
                  {
                    "id": "track",
                    "label": "Track",
                    "type": "select",
                    "required": true,
                    "options": ["Crew", "Medical"],
                    "roleAssignments": {"Crew": ["CREW"], "Medical": ["MEDICAL"]}
                  },
                  {
                    "id": "crewTier",
                    "label": "Crew Tier",
                    "type": "radio",
                    "required": true,
                    "visibleToRoles": ["CREW"],
                    "options": ["Pilot", "Ground"],
                    "roleAssignments": {"Pilot": ["PILOT_CREW"]}
                  },
                  {
                    "id": "adminOnly",
                    "label": "Admin Only",
                    "type": "text",
                    "visibility": "ADMIN_ONLY"
                  }
                ]
              },
              "logicRulesJson": [],
              "configJson": {"eventStartDate": "2026-10-03", "maxPerAccount": 5},
              "cutoffWindowsJson": [],
              "jobs": [
                {
                  "title": "Operations",
                  "shifts": [
                    {
                      "optionType": "SHIFT_POSITION",
                      "label": "Pilot Launch",
                      "visibleToRoles": ["PILOT_CREW"],
                      "maxCapacity": 10
                    },
                    {
                      "optionType": "SHIFT_POSITION",
                      "label": "Crew General",
                      "visibleToRoles": ["CREW"],
                      "maxCapacity": 10
                    },
                    {
                      "optionType": "SHIFT_POSITION",
                      "label": "Medical Tent",
                      "visibleToRoles": ["MEDICAL"],
                      "maxCapacity": 10
                    }
                  ]
                }
              ]
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(savePayload))
                .andExpect(status().isOk());

        // 1. Public form delivery includes derivable-role fields/options & availableRoles, while activeRoles stays base-only
        MvcResult publicRes = mockMvc.perform(get("/api/registration/forms/{slug}", "live-roles-2026")
                        .header("Authorization", "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeRoles", hasItems("DEFAULT_VOL", "VIP")))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("CREW"))))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("PILOT_CREW"))))
                .andExpect(jsonPath("$.availableRoles", hasSize(5)))
                .andExpect(jsonPath("$.schemaJson.fields[*].id", hasItems("track", "crewTier")))
                .andExpect(jsonPath("$.schemaJson.fields[*].id", not(hasItem("adminOnly"))))
                .andExpect(jsonPath("$.options[*].label", hasItems("Pilot Launch", "Crew General", "Medical Tent")))
                .andReturn();

        JsonNode publicJson = objectMapper.readTree(publicRes.getResponse().getContentAsString());
        UUID pilotLaunchId = null;
        UUID crewGeneralId = null;
        UUID medicalTentId = null;
        for (JsonNode opt : publicJson.get("options")) {
            String label = opt.get("label").asText();
            UUID id = UUID.fromString(opt.get("id").asText());
            if ("Pilot Launch".equals(label)) pilotLaunchId = id;
            if ("Crew General".equals(label)) crewGeneralId = id;
            if ("Medical Tent".equals(label)) medicalTentId = id;
        }
        assertNotNull(pilotLaunchId);
        assertNotNull(crewGeneralId);
        assertNotNull(medicalTentId);

        // 2. Multi-hop convergence enforces required on newly unlocked crewTier
        String missingHopPayload = """
            {
              "participantProfile": {"firstName": "Maya", "lastName": "Lin"},
              "answers": {"track": "Crew"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p1",
                "participantName": "Maya Lin",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Maya Lin",
                "signatureData": "data:image/png;base64,abc"
              }]
            }
            """.formatted(crewGeneralId, waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/{slug}/submit", "live-roles-2026")
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingHopPayload))
                .andExpect(status().isBadRequest());

        // 3. Full multi-hop submit: Crew -> CREW -> unlocks crewTier=Pilot -> PILOT_CREW -> allows Pilot Launch option
        String fullHopPayload = """
            {
              "participantProfile": {"firstName": "Maya", "lastName": "Lin"},
              "answers": {"track": "Crew", "crewTier": "Pilot"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p1",
                "participantName": "Maya Lin",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Maya Lin",
                "signatureData": "data:image/png;base64,abc"
              }]
            }
            """.formatted(pilotLaunchId, waiverTemplate.getId());

        MvcResult submitRes = mockMvc.perform(post("/api/registration/forms/{slug}/submit", "live-roles-2026")
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullHopPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.activeRoles", hasItems("DEFAULT_VOL", "VIP", "CREW", "PILOT_CREW")))
                .andExpect(jsonPath("$.answersJson.crewTier").value("Pilot"))
                .andReturn();

        UUID submissionId = UUID.fromString(
                objectMapper.readTree(submitRes.getResponse().getContentAsString()).get("id").asText());

        // 4. swapOption revalidates converged roles: Crew General (CREW) succeeds, Medical Tent (MEDICAL) fails
        mockMvc.perform(post("/api/registration/submissions/{id}/swap", submissionId)
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "oldOptionId", pilotLaunchId,
                                "newOptionId", crewGeneralId))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/registration/submissions/{id}/swap", submissionId)
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "oldOptionId", crewGeneralId,
                                "newOptionId", medicalTentId))))
                .andExpect(status().isBadRequest());

        // 5. updateSubmission revalidates & revokes old SYSTEM_QUESTION_RULE roles (CREW, PILOT_CREW) and grants MEDICAL, preserving VIP
        String updatePayload = """
            {
              "answers": {"track": "Medical", "crewTier": "Pilot"}
            }
            """;

        mockMvc.perform(put("/api/registration/submissions/{id}", submissionId)
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updatePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeRoles", hasItems("DEFAULT_VOL", "VIP", "MEDICAL")))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("CREW"))))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("PILOT_CREW"))));

        List<String> updatedUserRoleCodes = userRoleRepository
                .findWithRoleByOrgAndEventAndUser(orgId, "EVT-LIVE-ROLES", "maya@example.com")
                .stream()
                .map(ur -> ur.getRole().getCode())
                .toList();
        assertTrue(updatedUserRoleCodes.containsAll(List.of("VIP", "MEDICAL")));
        assertFalse(updatedUserRoleCodes.contains("CREW"));
        assertFalse(updatedUserRoleCodes.contains("PILOT_CREW"));
    }

    private UUID createForm(String slug, String title, String externalEventId) throws Exception {
        String payload = objectMapper.writeValueAsString(Map.of(
                "slug", slug,
                "title", title,
                "formMode", "SHIFTS_AND_ROLES",
                "externalEventId", externalEventId,
                "eventTimezone", "America/Denver",
                "goLiveAtUtc", OffsetDateTime.now(ZoneOffset.UTC).minusDays(1).toString(),
                "isActive", true
        ));
        MvcResult res = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createRole(UUID formId, String code, String label, boolean isDefault) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/registration/admin/forms/{formId}/roles", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "code", code,
                                "label", label,
                                "isDefault", isDefault))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private String buildSubmissionPayload(String dob, UUID shiftId) {
        return """
            {
              "participantProfile": {"firstName": "Maya", "lastName": "Lin", "dob": "%s"},
              "answers": {"dob": "%s"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p1",
                "participantName": "Maya Lin",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Maya Lin",
                "signatureData": "data:image/png;base64,abc"
              }]
            }
            """.formatted(dob, dob, shiftId, waiverTemplate.getId());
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
