package com.kahua.registration.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.kahua.registration.entity.AgreementTemplate;
import com.kahua.registration.entity.FormMode;
import com.kahua.registration.entity.RegistrationForm;
import com.kahua.registration.entity.RegistrationFormVersion;
import com.kahua.registration.entity.RegistrationOption;
import com.kahua.registration.entity.RegistrationRole;
import com.kahua.registration.entity.RegistrationRoleLink;
import com.kahua.registration.repository.AgreementTemplateRepository;
import com.kahua.registration.repository.RegistrationFormRepository;
import com.kahua.registration.repository.RegistrationFormVersionRepository;
import com.kahua.registration.repository.RegistrationOptionRepository;
import com.kahua.registration.repository.RegistrationRoleLinkRepository;
import com.kahua.registration.repository.RegistrationRoleRepository;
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

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class MedicalReleaseWaiverIntegrationTest {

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
    private AgreementTemplateRepository agreementTemplateRepository;

    @Autowired
    private RegistrationRoleRepository roleRepository;

    @Autowired
    private RegistrationRoleLinkRepository roleLinkRepository;

    @Autowired
    private EsignAgreementService esignAgreementService;

    private MockMvc mockMvc;
    private UUID orgId;
    private String adminToken;
    private String userAToken;
    private String userBToken;

    private RegistrationForm form;
    private RegistrationOption defaultOption;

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
                .slug("medical-camp-2026")
                .title("Medical Camp 2026")
                .formMode(FormMode.SHIFTS_AND_ROLES)
                .externalEventId("evt-medical-camp-2026")
                .eventTimezone("America/Denver")
                .goLiveAtUtc(OffsetDateTime.now(ZoneOffset.UTC).minusDays(1))
                .isActive(true)
                .build());

        RegistrationFormVersion formVersion = versionRepository.save(RegistrationFormVersion.builder()
                .form(form)
                .version(1)
                .schemaJson(objectMapper.readTree("""
                        {
                          "fields": [
                            { "id": "full_name", "type": "text", "label": "Full Name", "required": true }
                          ]
                        }
                        """))
                .logicRulesJson(objectMapper.createArrayNode())
                .configJson(objectMapper.readTree("{\"maxSubmissionsPerAccount\": 5}"))
                .cutoffWindowsJson(objectMapper.createArrayNode())
                .build());

        defaultOption = optionRepository.save(RegistrationOption.builder()
                .formVersion(formVersion)
                .optionType("SHIFT")
                .label("General Shift")
                .maxCapacity(20)
                .reservedCount(0)
                .metadataJson(objectMapper.createObjectNode())
                .visibleToRolesJson(objectMapper.createArrayNode())
                .sortOrder(1)
                .build());
    }

    @Test
    void perFormMedicalReleaseVersioningAndOrgWideOverride() throws Exception {
        // Org-wide template with key "medical_release"
        agreementTemplateRepository.save(AgreementTemplate.builder()
                .orgId(orgId)
                .formId(null)
                .templateKey("medical_release")
                .version(1)
                .type("MEDICAL_RELEASE")
                .ageRule("ALL_AGES")
                .requirementMode("REQUIRED")
                .title("Org-Wide Medical Release")
                .summaryBulletsJson(objectMapper.createArrayNode())
                .bodyHtml("<p>Org-wide medical release</p>")
                .contentHash(esignAgreementService.sha256Hex("<p>Org-wide medical release</p>"))
                .enforcementPolicy("STATUS_ONLY")
                .requiresResign(false)
                .isActive(true)
                .build());

        // Create form-specific v1 via admin endpoint
        MvcResult v1Result = mockMvc.perform(post("/api/registration/admin/agreements")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "formId": "%s",
                                  "templateKey": "medical_release",
                                  "type": "MEDICAL_RELEASE",
                                  "ageRule": "ALL_AGES",
                                  "requirementMode": "REQUIRED",
                                  "title": "Camp 2026 Medical Release v1",
                                  "bodyHtml": "<p>I authorize emergency medical care v1.</p>",
                                  "enforcementPolicy": "SOFT_WARN",
                                  "requiresResign": false
                                }
                                """.formatted(form.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.formId").value(form.getId().toString()))
                .andExpect(jsonPath("$.enforcementPolicy").value("SOFT_WARN"))
                .andExpect(jsonPath("$.requiresResign").value(false))
                .andExpect(jsonPath("$.isActive").value(true))
                .andReturn();

        UUID v1Id = UUID.fromString(objectMapper.readTree(v1Result.getResponse().getContentAsString()).get("id").asText());

        // Create form-specific v2 via admin endpoint -> v1 becomes isActive = false
        MvcResult v2Result = mockMvc.perform(post("/api/registration/admin/agreements")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "formId": "%s",
                                  "templateKey": "medical_release",
                                  "type": "MEDICAL_RELEASE",
                                  "ageRule": "ALL_AGES",
                                  "requirementMode": "REQUIRED",
                                  "title": "Camp 2026 Medical Release v2",
                                  "bodyHtml": "<p>I authorize emergency medical care v2.</p>",
                                  "enforcementPolicy": "HARD_BLOCK",
                                  "requiresResign": true
                                }
                                """.formatted(form.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.enforcementPolicy").value("HARD_BLOCK"))
                .andExpect(jsonPath("$.requiresResign").value(true))
                .andExpect(jsonPath("$.isActive").value(true))
                .andReturn();

        UUID v2Id = UUID.fromString(objectMapper.readTree(v2Result.getResponse().getContentAsString()).get("id").asText());

        AgreementTemplate v1Reloaded = agreementTemplateRepository.findById(v1Id).orElseThrow();
        assertFalse(v1Reloaded.getIsActive());
        AgreementTemplate v2Reloaded = agreementTemplateRepository.findById(v2Id).orElseThrow();
        assertTrue(v2Reloaded.getIsActive());

        // Public form resolves only form-specific v2 (overriding org-wide)
        mockMvc.perform(get("/api/registration/forms/" + form.getSlug()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agreements", hasSize(1)))
                .andExpect(jsonPath("$.agreements[0].id").value(v2Id.toString()))
                .andExpect(jsonPath("$.agreements[0].version").value(2))
                .andExpect(jsonPath("$.agreements[0].enforcementPolicy").value("HARD_BLOCK"))
                .andExpect(jsonPath("$.agreements[0].requiresResign").value(true));

        // Admin form detail also includes agreements
        mockMvc.perform(get("/api/registration/admin/forms/" + form.getId())
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agreements", hasSize(1)))
                .andExpect(jsonPath("$.agreements[0].id").value(v2Id.toString()));

        // Version history endpoint lists both v2 and v1
        mockMvc.perform(get("/api/registration/admin/forms/" + form.getId() + "/agreements/versions")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].version").value(2))
                .andExpect(jsonPath("$[1].version").value(1));
    }

    @Test
    void signedAgreementStaysOnV1AndResignControlTransitionsStatus() throws Exception {
        // 1. Create form-specific Medical Release v1
        MvcResult v1Result = mockMvc.perform(post("/api/registration/admin/agreements")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "formId": "%s",
                                  "templateKey": "medical_release",
                                  "type": "MEDICAL_RELEASE",
                                  "title": "Medical Release v1",
                                  "bodyHtml": "<p>Medical Release v1 body</p>",
                                  "enforcementPolicy": "SOFT_WARN",
                                  "requiresResign": false
                                }
                                """.formatted(form.getId())))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode v1Json = objectMapper.readTree(v1Result.getResponse().getContentAsString());
        UUID v1Id = UUID.fromString(v1Json.get("id").asText());
        String v1Hash = v1Json.get("contentHash").asText();

        // 2. User A signs v1 using a base64 PNG signature pad payload
        String drawPadSignature = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
        MvcResult submitResult = mockMvc.perform(post("/api/registration/forms/" + form.getSlug() + "/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "answers": { "full_name": "Maya Lin" },
                                  "selectedOptionIds": ["%s"],
                                  "signedAgreements": [
                                    {
                                      "templateVersionId": "%s",
                                      "participantId": "maya@example.com",
                                      "participantName": "Maya Lin",
                                      "esignConsentAccepted": true,
                                      "signerName": "Maya Lin",
                                      "signatureData": "%s",
                                      "expectedSnapshotHash": "%s"
                                    }
                                  ]
                                }
                                """.formatted(defaultOption.getId(), v1Id, drawPadSignature, v1Hash)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.waiverStatus").value("SIGNED"))
                .andExpect(jsonPath("$.enforcementPolicy").value("SOFT_WARN"))
                .andExpect(jsonPath("$.signedAgreements[0].templateVersionId").value(v1Id.toString()))
                .andExpect(jsonPath("$.signedAgreements[0].templateVersion").value(1))
                .andReturn();

        UUID submissionId = UUID.fromString(objectMapper.readTree(submitResult.getResponse().getContentAsString()).get("id").asText());

        // 3. Admin publishes v2 with requiresResign = false -> v1 signer remains SIGNED!
        mockMvc.perform(post("/api/registration/admin/agreements")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "formId": "%s",
                                  "templateKey": "medical_release",
                                  "type": "MEDICAL_RELEASE",
                                  "title": "Medical Release v2 (typo fix)",
                                  "bodyHtml": "<p>Medical Release v2 minor typo fix</p>",
                                  "enforcementPolicy": "SOFT_WARN",
                                  "requiresResign": false
                                }
                                """.formatted(form.getId())))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/registration/admin/submissions/" + submissionId)
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waiverStatus").value("SIGNED"))
                .andExpect(jsonPath("$.signedAgreements", hasSize(1)))
                .andExpect(jsonPath("$.signedAgreements[0].templateVersionId").value(v1Id.toString()));

        // 4. Admin publishes v3 with requiresResign = true and HARD_BLOCK -> v1 signer is now RESIGN_REQUIRED!
        MvcResult v3Result = mockMvc.perform(post("/api/registration/admin/agreements")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "formId": "%s",
                                  "templateKey": "medical_release",
                                  "type": "MEDICAL_RELEASE",
                                  "title": "Medical Release v3 (material change)",
                                  "bodyHtml": "<p>Medical Release v3 material legal change</p>",
                                  "enforcementPolicy": "HARD_BLOCK",
                                  "requiresResign": true
                                }
                                """.formatted(form.getId())))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode v3Json = objectMapper.readTree(v3Result.getResponse().getContentAsString());
        UUID v3Id = UUID.fromString(v3Json.get("id").asText());
        String v3Hash = v3Json.get("contentHash").asText();

        mockMvc.perform(get("/api/registration/admin/submissions/" + submissionId)
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waiverStatus").value("RESIGN_REQUIRED"))
                .andExpect(jsonPath("$.enforcementPolicy").value("HARD_BLOCK"))
                .andExpect(jsonPath("$.signedAgreements", hasSize(1)))
                .andExpect(jsonPath("$.signedAgreements[0].templateVersionId").value(v1Id.toString()));

        // 5. User A re-signs v3 via PUT /api/registration/submissions/{id} -> v1 history is preserved AND status returns to SIGNED
        mockMvc.perform(put("/api/registration/submissions/" + submissionId)
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "answers": { "full_name": "Maya Lin" },
                                  "signedAgreements": [
                                    {
                                      "templateVersionId": "%s",
                                      "participantId": "maya@example.com",
                                      "participantName": "Maya Lin",
                                      "esignConsentAccepted": true,
                                      "signerName": "Maya Lin",
                                      "signatureData": "Maya Lin",
                                      "expectedSnapshotHash": "%s"
                                    }
                                  ]
                                }
                                """.formatted(v3Id, v3Hash)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waiverStatus").value("SIGNED"))
                .andExpect(jsonPath("$.signedAgreements", hasSize(2)));

        // Verify in admin list that both v1 and v3 signatures are preserved
        mockMvc.perform(get("/api/registration/admin/submissions")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .param("formId", form.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].waiverStatus").value("SIGNED"))
                .andExpect(jsonPath("$[0].signedAgreements", hasSize(2)))
                .andExpect(jsonPath("$[0].signedAgreements[*].templateVersion", hasItem(1)))
                .andExpect(jsonPath("$[0].signedAgreements[*].templateVersion", hasItem(3)));
    }

    @Test
    void roleGatedMedicalReleaseEnforcedOnlyForMatchingRole() throws Exception {
        RegistrationRole nurseRole = roleRepository.save(RegistrationRole.builder()
                .orgId(orgId)
                .externalEventId("evt-medical-camp-2026")
                .code("NURSE")
                .label("Camp Nurse")
                .isDefault(false)
                .build());

        roleLinkRepository.save(RegistrationRoleLink.builder()
                .orgId(orgId)
                .form(form)
                .linkCode("NURSE-2026")
                .label("Nurse Invite")
                .roleIdsJson(objectMapper.valueToTree(List.of(nurseRole.getId().toString())))
                .isActive(true)
                .build());

        MvcResult waiverRes = mockMvc.perform(post("/api/registration/admin/agreements")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "formId": "%s",
                                  "templateKey": "nurse_medical_release",
                                  "type": "MEDICAL_RELEASE",
                                  "title": "Nurse Medical Release",
                                  "bodyHtml": "<p>Nurse-specific medical waiver</p>",
                                  "visibleToRoles": ["NURSE"],
                                  "enforcementPolicy": "HARD_BLOCK",
                                  "requiresResign": true
                                }
                                """.formatted(form.getId())))
                .andExpect(status().isCreated())
                .andReturn();
        UUID waiverId = UUID.fromString(objectMapper.readTree(waiverRes.getResponse().getContentAsString()).get("id").asText());

        // Non-nurse user B submits without signing the nurse-gated waiver -> succeeds with NOT_APPLICABLE
        mockMvc.perform(post("/api/registration/forms/" + form.getSlug() + "/submit")
                        .header("Authorization", userBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "answers": { "full_name": "Alex Rivera" },
                                  "selectedOptionIds": ["%s"],
                                  "signedAgreements": []
                                }
                                """.formatted(defaultOption.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.waiverStatus").value("NOT_APPLICABLE"));

        // Nurse user A (via linkCode NURSE-2026) cannot submit without signing the nurse-gated waiver
        mockMvc.perform(post("/api/registration/forms/" + form.getSlug() + "/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "linkCode": "NURSE-2026",
                                  "answers": { "full_name": "Maya Lin" },
                                  "selectedOptionIds": ["%s"],
                                  "signedAgreements": []
                                }
                                """.formatted(defaultOption.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Nurse Medical Release")));

        // Nurse user A signs the waiver -> succeeds with SIGNED and HARD_BLOCK policy
        mockMvc.perform(post("/api/registration/forms/" + form.getSlug() + "/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "linkCode": "NURSE-2026",
                                  "answers": { "full_name": "Maya Lin" },
                                  "selectedOptionIds": ["%s"],
                                  "signedAgreements": [
                                    {
                                      "templateVersionId": "%s",
                                      "participantId": "maya@example.com",
                                      "participantName": "Maya Lin",
                                      "esignConsentAccepted": true,
                                      "signerName": "Maya Lin",
                                      "signatureData": "Maya Lin"
                                    }
                                  ]
                                }
                                """.formatted(defaultOption.getId(), waiverId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.waiverStatus").value("SIGNED"))
                .andExpect(jsonPath("$.enforcementPolicy").value("HARD_BLOCK"));
    }

    private String buildJwt(String username, String roles, UUID orgId) {
        long now = System.currentTimeMillis();
        Key key = Keys.hmacShaKeyFor("your-256-bit-secret-your-256-bit-secret".getBytes());
        return "Bearer " + Jwts.builder()
                .setSubject(username)
                .claim("roles", roles)
                .claim("orgIds", orgId.toString())
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + 3600000))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }
}
