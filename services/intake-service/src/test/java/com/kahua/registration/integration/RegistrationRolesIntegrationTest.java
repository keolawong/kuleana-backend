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
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class RegistrationRolesIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RegistrationFormRepository formRepository;

    @Autowired
    private RegistrationFormVersionRepository versionRepository;

    @Autowired
    private RegistrationOptionRepository optionRepository;

    @Autowired
    private RegistrationSubmissionRepository submissionRepository;

    @Autowired
    private RegistrationAuditLogRepository auditLogRepository;

    @Autowired
    private AgreementTemplateRepository agreementTemplateRepository;

    @Autowired
    private SignedAgreementRepository signedAgreementRepository;

    @Autowired
    private EsignAgreementService esignAgreementService;

    private MockMvc mockMvc;
    private UUID orgId;
    private String adminToken;
    private String userAToken;
    private String userBToken;

    private RegistrationForm form;
    private RegistrationForm otherEventForm;
    private RegistrationOption publicOption;
    private RegistrationOption crewOption;
    private RegistrationOption vipOrCrewOption;
    private AgreementTemplate waiverTemplate;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();

        orgId = UUID.randomUUID();
        adminToken = buildJwt("admin@example.com", "ADMIN", orgId);
        userAToken = buildJwt("maya@example.com", "USER", orgId);
        userBToken = buildJwt("alex@example.com", "USER", orgId);

        form = formRepository.save(RegistrationForm.builder()
                .orgId(orgId)
                .slug("roles-event-2026")
                .title("Roles Event 2026")
                .formMode(FormMode.SHIFTS_AND_ROLES)
                .externalEventId("EVT-2026-MAIN")
                .eventTimezone("America/Denver")
                .goLiveAtUtc(OffsetDateTime.now(ZoneOffset.UTC).minusDays(1))
                .isActive(true)
                .build());

        otherEventForm = formRepository.save(RegistrationForm.builder()
                .orgId(orgId)
                .slug("other-event-2026")
                .title("Other Event 2026")
                .formMode(FormMode.GENERAL_EVENT)
                .externalEventId(null)
                .eventTimezone("America/Denver")
                .goLiveAtUtc(OffsetDateTime.now(ZoneOffset.UTC).minusDays(1))
                .isActive(true)
                .build());

        RegistrationFormVersion version = versionRepository.save(RegistrationFormVersion.builder()
                .form(form)
                .version(1)
                .schemaJson(objectMapper.readTree("""
                    {
                      "fields": [
                        {"id": "shirtSize", "label": "Shirt Size", "required": true, "visibility": "PUBLIC"},
                        {"id": "crewCert", "label": "Crew Cert", "required": true, "visibility": "PUBLIC", "visibleToRoles": ["CREW"]},
                        {"id": "vipOrCrewNote", "label": "VIP or Crew Note", "required": false, "visibility": "PUBLIC", "visibleToRoles": ["VIP", "CREW"]},
                        {"id": "dob", "label": "Date of Birth", "type": "date", "required": true, "visibility": "PUBLIC"}
                      ]
                    }
                    """))
                .logicRulesJson(objectMapper.readTree("[]"))
                .configJson(objectMapper.readTree("""
                    {"eventStartDate": "2026-10-03", "maxPerAccount": 5}
                    """))
                .cutoffWindowsJson(objectMapper.readTree("[]"))
                .build());

        publicOption = optionRepository.save(RegistrationOption.builder()
                .formVersion(version)
                .optionType("SHIFT_POSITION")
                .label("General Greeter")
                .metadataJson(objectMapper.createObjectNode())
                .visibleToRolesJson(objectMapper.createArrayNode())
                .maxCapacity(10)
                .build());

        crewOption = optionRepository.save(RegistrationOption.builder()
                .formVersion(version)
                .optionType("SHIFT_POSITION")
                .label("Flight Crew")
                .metadataJson(objectMapper.createObjectNode())
                .visibleToRolesJson(objectMapper.readTree("[\"CREW\"]"))
                .maxCapacity(10)
                .build());

        vipOrCrewOption = optionRepository.save(RegistrationOption.builder()
                .formVersion(version)
                .optionType("SHIFT_POSITION")
                .label("VIP Lounge Access")
                .metadataJson(objectMapper.createObjectNode())
                .visibleToRolesJson(objectMapper.readTree("[\"VIP\", \"CREW\"]"))
                .maxCapacity(10)
                .build());

        String waiverBody = "<p>Standard Waiver</p>";
        waiverTemplate = agreementTemplateRepository.save(AgreementTemplate.builder()
                .orgId(orgId)
                .templateKey("WAIVER")
                .version(1)
                .type("LIABILITY_WAIVER")
                .ageRule("ALL_AGES")
                .requirementMode("REQUIRED")
                .title("Liability Waiver")
                .summaryBulletsJson(objectMapper.readTree("[\"Stay safe\"]"))
                .bodyHtml(waiverBody)
                .contentHash(esignAgreementService.sha256Hex(waiverBody))
                .isActive(true)
                .build());
    }

    @Test
    void roleResolutionLinkOverrideUnionVisibilityAndEventIsolation() throws Exception {
        // Create roles on main form
        UUID generalRoleId = createRole(form.getId(), "GENERAL", "General", true);
        UUID crewRoleId = createRole(form.getId(), "CREW", "Crew", false);
        UUID vipRoleId = createRole(form.getId(), "VIP", "VIP", false);

        // Event isolation: creating GENERAL on otherEventForm (FORM:<id>) succeeds without conflict
        createRole(otherEventForm.getId(), "GENERAL", "Other General", true);

        // List roles on main form -> 3 roles
        mockMvc.perform(get("/api/registration/admin/forms/{formId}/roles", form.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)));

        // Assign VIP to userA
        mockMvc.perform(put("/api/registration/admin/forms/{formId}/user-roles/{userId}", form.getId(), "maya@example.com")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("roleIds", List.of(vipRoleId)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].roleCode").value("VIP"));

        // Create role link for CREW
        MvcResult linkRes = mockMvc.perform(post("/api/registration/admin/forms/{formId}/role-links", form.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "linkCode", "crew2026",
                                "label", "Crew Invite",
                                "roleIds", List.of(crewRoleId),
                                "isActive", true))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.linkCode").value("crew2026"))
                .andReturn();
        String linkId = objectMapper.readTree(linkRes.getResponse().getContentAsString()).get("id").asText();

        // 1. Plain link for userB (no assigned roles) -> only GENERAL (default)
        mockMvc.perform(get("/api/registration/forms/{slug}", form.getSlug())
                        .header("Authorization", "Bearer " + userBToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeRoles", contains("GENERAL")))
                .andExpect(jsonPath("$.options", hasSize(1)))
                .andExpect(jsonPath("$.options[0].label").value("General Greeter"))
                .andExpect(jsonPath("$.schemaJson.fields[*].id", contains("shirtSize", "dob")));

        // 2. Plain link for userA (assigned VIP) -> GENERAL U VIP
        mockMvc.perform(get("/api/registration/forms/{slug}", form.getSlug())
                        .header("Authorization", "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeRoles", containsInAnyOrder("GENERAL", "VIP")))
                .andExpect(jsonPath("$.options[*].label", containsInAnyOrder("General Greeter", "VIP Lounge Access")))
                .andExpect(jsonPath("$.schemaJson.fields[*].id", containsInAnyOrder("shirtSize", "vipOrCrewNote", "dob")));

        // 3. Custom role link (?r=crew2026) for userA -> CREW U VIP (overrides default GENERAL, keeps admin-assigned VIP!)
        mockMvc.perform(get("/api/registration/forms/{slug}", form.getSlug())
                        .param("r", "crew2026")
                        .header("Authorization", "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appliedLinkCode").value("crew2026"))
                .andExpect(jsonPath("$.activeRoles", containsInAnyOrder("CREW", "VIP")))
                .andExpect(jsonPath("$.activeRoles", not(hasItem("GENERAL"))))
                .andExpect(jsonPath("$.options", hasSize(3)))
                .andExpect(jsonPath("$.schemaJson.fields", hasSize(4)));

        // 4. Admin Preview: unfiltered returns all options & availableRoles; filtered returns only CREW
        mockMvc.perform(get("/api/registration/forms/{slug}", form.getSlug())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previewAllowed").value(true))
                .andExpect(jsonPath("$.availableRoles", hasSize(3)))
                .andExpect(jsonPath("$.options", hasSize(3)));

        mockMvc.perform(get("/api/registration/forms/{slug}", form.getSlug())
                        .param("previewRoles", "VIP")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeRoles", contains("VIP")))
                .andExpect(jsonPath("$.options[*].label", containsInAnyOrder("General Greeter", "VIP Lounge Access")));

        // Update role link to inactive -> falls back to default
        mockMvc.perform(put("/api/registration/admin/role-links/{linkId}", linkId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isActive\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isActive").value(false));

        mockMvc.perform(get("/api/registration/forms/{slug}", form.getSlug())
                        .param("r", "crew2026")
                        .header("Authorization", "Bearer " + userBToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appliedLinkCode").doesNotExist())
                .andExpect(jsonPath("$.activeRoles", contains("GENERAL")));

        // Delete role link
        mockMvc.perform(delete("/api/registration/admin/role-links/{linkId}", linkId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isNoContent());

        assertNotNull(generalRoleId);
    }

    @Test
    void complianceGuardrailRejectsRestrictingDobFieldOnSaveForm() throws Exception {
        String badPayload = """
            {
              "schemaJson": {
                "fields": [
                  {"id": "dob", "label": "DOB", "type": "date", "required": true, "visibleToRoles": ["VIP"]}
                ]
              },
              "logicRulesJson": [],
              "publish": false
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", form.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badPayload))
                .andExpect(status().isBadRequest());
    }

    @Test
    void submissionValidatesOptionsSkipsHiddenRequiredPersistsRolesAndSurvivesRoleDeletion() throws Exception {
        createRole(form.getId(), "GENERAL", "General", true);
        UUID crewRoleId = createRole(form.getId(), "CREW", "Crew", false);

        mockMvc.perform(post("/api/registration/admin/forms/{formId}/role-links", form.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "linkCode", "crewlink",
                                "label", "Crew Link",
                                "roleIds", List.of(crewRoleId),
                                "isActive", true))))
                .andExpect(status().isCreated());

        // 1. UserB (GENERAL only) tries to submit crewOption -> 400 Bad Request
        String unauthorizedOptionPayload = """
            {
              "participantProfile": {"firstName": "Alex", "lastName": "Kim", "dob": "1992-05-01"},
              "answers": {"shirtSize": "M", "dob": "1992-05-01"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p1",
                "participantName": "Alex Kim",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Alex Kim",
                "signatureData": "data:image/png;base64,abc"
              }]
            }
            """.formatted(crewOption.getId(), waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/{slug}/submit", form.getSlug())
                        .header("Authorization", "Bearer " + userBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unauthorizedOptionPayload))
                .andExpect(status().isBadRequest());

        // 2. UserB submits publicOption without crewCert (required only for CREW) -> 201 Created!
        String validGeneralPayload = """
            {
              "participantProfile": {"firstName": "Alex", "lastName": "Kim", "dob": "1992-05-01"},
              "answers": {"shirtSize": "M", "dob": "1992-05-01", "crewCert": "STALE"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p1",
                "participantName": "Alex Kim",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Alex Kim",
                "signatureData": "data:image/png;base64,abc"
              }]
            }
            """.formatted(publicOption.getId(), waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/{slug}/submit", form.getSlug())
                        .header("Authorization", "Bearer " + userBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validGeneralPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.activeRoles", contains("GENERAL")))
                .andExpect(jsonPath("$.answersJson.crewCert").doesNotExist());

        // 3. UserA submits with linkCode=crewlink and crewOption + crewCert -> 201 Created, activeRoles=[CREW], appliedLinkCode=crewlink
        String validCrewPayload = """
            {
              "linkCode": "crewlink",
              "participantProfile": {"firstName": "Maya", "lastName": "Lin", "dob": "1990-01-15"},
              "answers": {"shirtSize": "S", "dob": "1990-01-15", "crewCert": "CERT-99"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [{
                "templateVersionId": "%s",
                "participantId": "p2",
                "participantName": "Maya Lin",
                "isMinor": false,
                "esignConsentAccepted": true,
                "signerName": "Maya Lin",
                "signatureData": "data:image/png;base64,xyz"
              }]
            }
            """.formatted(crewOption.getId(), waiverTemplate.getId());

        MvcResult crewSubmitRes = mockMvc.perform(post("/api/registration/forms/{slug}/submit", form.getSlug())
                        .header("Authorization", "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCrewPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.activeRoles", contains("CREW")))
                .andExpect(jsonPath("$.appliedLinkCode").value("crewlink"))
                .andReturn();

        UUID submissionId = UUID.fromString(
                objectMapper.readTree(crewSubmitRes.getResponse().getContentAsString()).get("id").asText());

        // Verify audit log persisted activeRoles and appliedLinkCode
        List<RegistrationAuditLog> logs = auditLogRepository.findBySubmissionIdOrderByCreatedAtUtcDesc(submissionId);
        assertFalse(logs.isEmpty());
        assertEquals("crewlink", logs.get(0).getAfterJson().get("appliedLinkCode").asText());
        assertEquals("CREW", logs.get(0).getAfterJson().get("activeRoles").get(0).asText());

        // 4. Delete CREW role -> submission and signed agreement remain intact!
        mockMvc.perform(delete("/api/registration/admin/roles/{roleId}", crewRoleId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isNoContent());

        RegistrationSubmission persisted = submissionRepository.findById(submissionId).orElseThrow();
        assertEquals("crewlink", persisted.getAppliedLinkCode());
        assertEquals(1, signedAgreementRepository.findBySubmissionId(submissionId).size());
    }

    private UUID createRole(UUID formId, String code, String label, boolean isDefault) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/registration/admin/forms/{formId}/roles", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "code", code,
                                "label", label,
                                "isDefault", isDefault))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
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
