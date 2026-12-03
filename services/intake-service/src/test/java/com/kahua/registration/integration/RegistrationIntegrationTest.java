package com.kahua.registration.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.kahua.registration.entity.AgreementTemplate;
import com.kahua.registration.entity.FormMode;
import com.kahua.registration.entity.RegistrationForm;
import com.kahua.registration.entity.RegistrationFormVersion;
import com.kahua.registration.entity.RegistrationOption;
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
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class RegistrationIntegrationTest {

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
    private EsignAgreementService esignAgreementService;

    private MockMvc mockMvc;
    private UUID orgId;
    private UUID otherOrgId;
    private String userAToken;
    private String userBToken;
    private String adminToken;
    private String otherOrgAdminToken;

    private RegistrationForm liveForm;
    private RegistrationOption optionA;
    private RegistrationOption optionB;
    private AgreementTemplate waiverTemplate;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();

        orgId = UUID.randomUUID();
        otherOrgId = UUID.randomUUID();
        userAToken = buildJwt("maya@example.com", "USER", orgId);
        userBToken = buildJwt("alex@example.com", "USER", orgId);
        adminToken = buildJwt("admin@example.com", "ADMIN", orgId);
        otherOrgAdminToken = buildJwt("other-admin@example.com", "ADMIN", otherOrgId);

        liveForm = formRepository.save(RegistrationForm.builder()
                .orgId(orgId)
                .slug("fiesta-2026")
                .title("Balloon Fiesta Volunteers 2026")
                .formMode(FormMode.SHIFTS_AND_ROLES)
                .eventTimezone("America/Denver")
                .goLiveAtUtc(OffsetDateTime.now(ZoneOffset.UTC).minusDays(1))
                .isActive(true)
                .build());

        RegistrationFormVersion version = versionRepository.save(RegistrationFormVersion.builder()
                .form(liveForm)
                .version(1)
                .schemaJson(objectMapper.readTree("""
                    {
                      "fields": [
                        {"id": "shirtSize", "label": "Shirt Size", "required": true, "visibility": "PUBLIC"},
                        {"id": "bgCheck", "label": "Background Check", "required": false, "visibility": "ADMIN_ONLY"}
                      ]
                    }
                    """))
                .logicRulesJson(objectMapper.readTree("[]"))
                .configJson(objectMapper.readTree("""
                    {"eventStartDate": "2026-10-03", "maxPerAccount": 1}
                    """))
                .cutoffWindowsJson(objectMapper.readTree("[]"))
                .build());

        optionA = optionRepository.save(RegistrationOption.builder()
                .formVersion(version)
                .externalRefId(UUID.randomUUID().toString())
                .optionType("SHIFT_POSITION")
                .label("Morning Gate Scanner")
                .metadataJson(objectMapper.createObjectNode())
                .maxCapacity(1)
                .reservedCount(0)
                .build());

        optionB = optionRepository.save(RegistrationOption.builder()
                .formVersion(version)
                .externalRefId(UUID.randomUUID().toString())
                .optionType("SHIFT_POSITION")
                .label("Evening Gate Seller")
                .metadataJson(objectMapper.createObjectNode())
                .maxCapacity(5)
                .reservedCount(0)
                .build());

        String bodyHtml = "<p>I agree to the Balloon Fiesta volunteer waiver.</p>";
        waiverTemplate = agreementTemplateRepository.save(AgreementTemplate.builder()
                .orgId(orgId)
                .templateKey("liability-waiver")
                .version(1)
                .type("LIABILITY")
                .ageRule("ALL_AGES")
                .requirementMode("REQUIRED")
                .title("Volunteer Liability Waiver")
                .summaryBulletsJson(objectMapper.readTree("[\"Follow safety instructions\"]"))
                .bodyHtml(bodyHtml)
                .contentHash(esignAgreementService.sha256Hex(bodyHtml))
                .isActive(true)
                .build());
    }

    @Test
    void preGoLiveReturnsMetadataOnlyAndLiveStripsAdminOnly() throws Exception {
        formRepository.save(RegistrationForm.builder()
                .orgId(orgId)
                .slug("future-event")
                .title("Future Event")
                .formMode(FormMode.GENERAL_EVENT)
                .eventTimezone("America/Denver")
                .goLiveAtUtc(OffsetDateTime.now(ZoneOffset.UTC).plusDays(10))
                .isActive(true)
                .build());

        // Anonymous pre-go-live request -> metadata only
        mockMvc.perform(get("/api/registration/forms/future-event"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.live").value(false))
                .andExpect(jsonPath("$.title").value("Future Event"))
                .andExpect(jsonPath("$.schemaJson").doesNotExist())
                .andExpect(jsonPath("$.options").doesNotExist());

        // Live public request -> strips ADMIN_ONLY fields
        mockMvc.perform(get("/api/registration/forms/fiesta-2026"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.live").value(true))
                .andExpect(jsonPath("$.schemaJson.fields", hasSize(1)))
                .andExpect(jsonPath("$.schemaJson.fields[0].id").value("shirtSize"));
    }

    @Test
    void submitMinorWithGuardian_EnforcesCapacityQuotaSwapAndIdor() throws Exception {
        String submitPayload = """
            {
              "participantProfile": {"firstName": "Leo", "lastName": "Lin", "dob": "2012-04-10"},
              "answers": {"shirtSize": "M", "bgCheck": "HACKED"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [
                {
                  "templateVersionId": "%s",
                  "participantId": "minor-1",
                  "participantName": "Leo Lin",
                  "participantDob": "2012-04-10",
                  "esignConsentAccepted": true,
                  "signerName": "Maya Lin",
                  "signerRelationship": "Parent",
                  "guardianAuthorityAttested": true,
                  "minorAssentName": "Leo Lin",
                  "signatureData": "data:image/png;base64,AAA",
                  "expectedSnapshotHash": "%s"
                }
              ]
            }
            """.formatted(optionA.getId(), waiverTemplate.getId(), waiverTemplate.getContentHash());

        MvcResult result = mockMvc.perform(post("/api/registration/forms/fiesta-2026/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.confirmationCode", startsWith("REG-")))
                .andExpect(jsonPath("$.adminFieldsJson").doesNotExist())
                .andExpect(jsonPath("$.answersJson.bgCheck").doesNotExist())
                .andExpect(jsonPath("$.signedAgreements[0].isMinor").value(true))
                .andExpect(jsonPath("$.signedAgreements[0].minorAssentName").value("Leo Lin"))
                .andReturn();

        JsonNode created = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID submissionId = UUID.fromString(created.get("id").asText());

        // IDOR check: userB cannot read or cancel userA's submission
        mockMvc.perform(get("/api/registration/my-submissions/" + submissionId)
                        .header("Authorization", userBToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/registration/submissions/" + submissionId + "/cancel")
                        .header("Authorization", userBToken))
                .andExpect(status().isForbidden());

        // UserB trying to select full optionA (maxCapacity = 1) -> 409 Conflict
        String fullPayload = """
            {
              "participantProfile": {"firstName": "Alex", "lastName": "Kim", "dob": "1990-01-01"},
              "answers": {"shirtSize": "L"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [
                {
                  "templateVersionId": "%s",
                  "participantId": "adult-1",
                  "participantName": "Alex Kim",
                  "participantDob": "1990-01-01",
                  "esignConsentAccepted": true,
                  "signerName": "Alex Kim",
                  "signatureData": "Alex Kim"
                }
              ]
            }
            """.formatted(optionA.getId(), waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/fiesta-2026/submit")
                        .header("Authorization", userBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullPayload))
                .andExpect(status().isConflict());

        // UserA swaps optionA -> optionB
        mockMvc.perform(post("/api/registration/submissions/" + submissionId + "/swap")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldOptionId\":\"%s\",\"newOptionId\":\"%s\"}".formatted(optionA.getId(), optionB.getId())))
                .andExpect(status().isOk());

        // UserA hits maxPerAccount=1 -> 409 Conflict
        String secondPayload = """
            {
              "participantProfile": {"firstName": "Maya", "lastName": "Lin", "dob": "1985-01-01"},
              "answers": {"shirtSize": "S"},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [
                {
                  "templateVersionId": "%s",
                  "participantId": "adult-2",
                  "participantName": "Maya Lin",
                  "participantDob": "1985-01-01",
                  "esignConsentAccepted": true,
                  "signerName": "Maya Lin",
                  "signatureData": "Maya Lin"
                }
              ]
            }
            """.formatted(optionB.getId(), waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/fiesta-2026/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(secondPayload))
                .andExpect(status().isConflict());

        // Admin grants quota override -> second submission succeeds
        mockMvc.perform(put("/api/registration/admin/quotas/" + liveForm.getId())
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountUserId\":\"maya@example.com\",\"overrideMaxSubmissions\":2}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/registration/forms/fiesta-2026/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(secondPayload))
                .andExpect(status().isCreated());
    }

    @Test
    void rejectsMassAssignmentAndEnforcesAdminRbac() throws Exception {
        // Public endpoint rejects mass-assignment of paymentStatus / adminFields
        mockMvc.perform(post("/api/registration/forms/fiesta-2026/drafts")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentStatus\":\"PAID\",\"answers\":{\"shirtSize\":\"M\"}}"))
                .andExpect(status().isBadRequest());

        // Non-admin rejected from admin endpoint
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", userAToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isForbidden());

        // Admin from another org rejected by TenantSecurityUtil
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", otherOrgAdminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isForbidden());

        // Admin of same org succeeds
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].slug").value("fiesta-2026"));

        // Owner of same org succeeds
        String ownerToken = buildJwt("owner@example.com", "ROLE_OWNER", orgId);
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", ownerToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk());
    }

    @Test
    void createFormRequiresTitleAndEventOperation() throws Exception {
        String ownerToken = buildJwt("owner@example.com", "ROLE_OWNER", orgId);

        // Missing externalEventId -> 400
        mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", ownerToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slug\":\"missing-event\",\"title\":\"Spring Showcase\",\"formMode\":\"GENERAL_EVENT\"}"))
                .andExpect(status().isBadRequest());

        // Missing title -> 400
        mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", ownerToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slug\":\"missing-title\",\"externalEventId\":\"op-123\",\"formMode\":\"GENERAL_EVENT\"}"))
                .andExpect(status().isBadRequest());

        // Both title and externalEventId provided -> 201
        mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", ownerToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slug\":\"valid-showcase\",\"title\":\"Spring Showcase\",\"externalEventId\":\"op-123\",\"formMode\":\"GENERAL_EVENT\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("Spring Showcase"))
                .andExpect(jsonPath("$.externalEventId").value("op-123"));
    }

    @Test
    void updateFormDetailsAndPublishMultipleVersions() throws Exception {
        String adminToken = buildJwt("admin@example.com", "ROLE_ADMIN", orgId);

        // Edit form metadata via PUT /api/registration/admin/forms/{formId}
        mockMvc.perform(put("/api/registration/admin/forms/" + liveForm.getId())
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "2026 Volunteer Sign-up (Updated)",
                              "externalEventId": "event-999",
                              "formMode": "SHIFTS_AND_ROLES",
                              "description": "Updated sign-up instructions",
                              "eventTimezone": "America/Denver",
                              "isActive": true
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("2026 Volunteer Sign-up (Updated)"))
                .andExpect(jsonPath("$.externalEventId").value("event-999"))
                .andExpect(jsonPath("$.description").value("Updated sign-up instructions"));

        // Publish a new form version (v2) for the existing page
        mockMvc.perform(post("/api/registration/admin/forms/" + liveForm.getId() + "/versions")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "schemaJson": {"fields": [{"id": "tshirt", "type": "text", "label": "Shirt Size"}]},
                              "logicRulesJson": [],
                              "configJson": {"defaultMaxSubmissionsPerAccount": 3},
                              "cutoffWindowsJson": []
                            }
                            """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2));

        // Verify admin form detail reflects updated title and new active version v2
        mockMvc.perform(get("/api/registration/admin/forms/" + liveForm.getId())
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("2026 Volunteer Sign-up (Updated)"))
                .andExpect(jsonPath("$.externalEventId").value("event-999"))
                .andExpect(jsonPath("$.activeVersion").value(2));
    }

    @Test
    void saveFormDraftWithoutPublishingAndPreview() throws Exception {
        String adminToken = buildJwt("admin@example.com", "ROLE_ADMIN", orgId);

        // 1. Create a brand new unpublished form
        String createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "2026 Summer Gala",
                              "slug": "2026-summer-gala",
                              "externalEventId": "event-gala-2026",
                              "formMode": "GENERAL_EVENT",
                              "description": "Annual gala sign-up"
                            }
                            """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        JsonNode createdNode = objectMapper.readTree(createRes);
        String galaFormId = createdNode.get("id").asText();

        // 2. Admin preview of unpublished form succeeds without 404 error
        mockMvc.perform(get("/api/registration/forms/2026-summer-gala")
                        .header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slug").value("2026-summer-gala"))
                .andExpect(jsonPath("$.previewAllowed").value(true));

        // 3. Save draft with questions and options without publishing (publish: false)
        mockMvc.perform(put("/api/registration/admin/forms/" + galaFormId)
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "2026 Summer Gala Draft",
                              "externalEventId": "event-gala-2026",
                              "formMode": "GENERAL_EVENT",
                              "description": "Draft gala description",
                              "schemaJson": {
                                "fields": [
                                  {"id": "dietary", "type": "text", "label": "Dietary Restrictions", "required": true}
                                ]
                              },
                              "options": [
                                {"optionType": "GENERAL", "label": "VIP Table", "maxCapacity": 50}
                              ],
                              "publish": false
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("2026 Summer Gala Draft"))
                .andExpect(jsonPath("$.schemaJson.fields[0].id").value("dietary"))
                .andExpect(jsonPath("$.options[0].label").value("VIP Table"))
                .andExpect(jsonPath("$.hasDraft").value(true));

        // 4. Admin preview shows the saved draft questions and options
        mockMvc.perform(get("/api/registration/forms/2026-summer-gala")
                        .header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaJson.fields[0].id").value("dietary"))
                .andExpect(jsonPath("$.options[0].label").value("VIP Table"))
                .andExpect(jsonPath("$.previewAllowed").value(true));

        // 5. Unauthenticated public access does NOT see draft
        mockMvc.perform(get("/api/registration/forms/2026-summer-gala"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.live").value(false))
                .andExpect(jsonPath("$.schemaJson").doesNotExist());

        // 6. Now publish version 1
        mockMvc.perform(put("/api/registration/admin/forms/" + galaFormId)
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "2026 Summer Gala (Official)",
                              "externalEventId": "event-gala-2026",
                              "formMode": "GENERAL_EVENT",
                              "schemaJson": {
                                "fields": [
                                  {"id": "dietary", "type": "text", "label": "Dietary Restrictions", "required": true}
                                ]
                              },
                              "options": [
                                {"optionType": "GENERAL", "label": "VIP Table", "maxCapacity": 50}
                              ],
                              "publish": true
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publishedVersion").value(1))
                .andExpect(jsonPath("$.activeVersion").value(1));
    }

    @Test
    void jobGroupedPublicFormOmitsExternalRefIdAndJobIds() throws Exception {
        String adminToken = buildJwt("admin@example.com", "ROLE_ADMIN", orgId);

        String createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "Job Grouped Event",
                              "slug": "job-grouped-event",
                              "externalEventId": "event-jobs-1",
                              "formMode": "SHIFTS_AND_ROLES"
                            }
                            """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        String formId = objectMapper.readTree(createRes).get("id").asText();
        String secretShiftUuid = UUID.randomUUID().toString();

        mockMvc.perform(put("/api/registration/admin/forms/" + formId)
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "Job Grouped Event",
                              "schemaJson": {"fields": []},
                              "jobs": [
                                {
                                  "title": "Gate Hospitality",
                                  "description": "Greet guests at the main gate",
                                  "location": "North Gate",
                                  "requirements": "Must be 16+",
                                  "sortOrder": 1,
                                  "externalJobRef": "internal-job-ref-999",
                                  "shifts": [
                                    {
                                      "externalRefId": "%s",
                                      "optionType": "SHIFT_POSITION",
                                      "label": "Morning Shift",
                                      "maxCapacity": 10,
                                      "sortOrder": 1,
                                      "metadataJson": {
                                        "startTime": "08:00",
                                        "endTime": "12:00",
                                        "feeCents": 1500
                                      }
                                    }
                                  ]
                                }
                              ],
                              "publish": true
                            }
                            """.formatted(secretShiftUuid)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs", hasSize(1)))
                .andExpect(jsonPath("$.jobs[0].title").value("Gate Hospitality"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].shiftName").value("Morning Shift"));

        // Public GET must expose display fields and omit all internal IDs/externalRefIds
        MvcResult publicRes = mockMvc.perform(get("/api/registration/forms/job-grouped-event"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs", hasSize(1)))
                .andExpect(jsonPath("$.jobs[0].id").doesNotExist())
                .andExpect(jsonPath("$.jobs[0].externalJobRef").doesNotExist())
                .andExpect(jsonPath("$.jobs[0].title").value("Gate Hospitality"))
                .andExpect(jsonPath("$.jobs[0].description").value("Greet guests at the main gate"))
                .andExpect(jsonPath("$.jobs[0].location").value("North Gate"))
                .andExpect(jsonPath("$.jobs[0].requirements").value("Must be 16+"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].externalRefId").doesNotExist())
                .andExpect(jsonPath("$.jobs[0].shifts[0].jobTitle").value("Gate Hospitality"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].shiftName").value("Morning Shift"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].startTime").value("08:00"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].endTime").value("12:00"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].feeCents").value(1500))
                .andExpect(jsonPath("$.jobs[0].shifts[0].spotsRemaining").value(10))
                .andExpect(jsonPath("$.options[0].externalRefId").doesNotExist())
                .andReturn();

        String optionId = objectMapper.readTree(publicRes.getResponse().getContentAsString())
                .get("jobs").get(0).get("shifts").get(0).get("id").asText();

        // Submit and verify selection response also omits externalRefId
        String submitPayload = """
            {
              "participantProfile": {},
              "answers": {},
              "selectedOptionIds": ["%s"],
              "signedAgreements": [
                {
                  "templateVersionId": "%s",
                  "participantId": "maya@example.com",
                  "esignConsentAccepted": true,
                  "signerName": "Maya Lin",
                  "signatureData": "Maya Lin"
                }
              ]
            }
            """.formatted(optionId, waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/job-grouped-event/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.selections[0].externalRefId").doesNotExist())
                .andExpect(jsonPath("$.selections[0].label").value("Morning Shift"))
                .andExpect(jsonPath("$.signedAgreements[0].participantName").value("Maya Lin"))
                .andExpect(jsonPath("$.signedAgreements[0].isMinor").value(false));
    }

    @Test
    void submitWithEmptyParticipantProfileAndIsMinorDeclaredResolvesMinor() throws Exception {
        String adminToken = buildJwt("admin@example.com", "ROLE_ADMIN", orgId);

        String createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "Zero Default Fields Form",
                              "slug": "zero-default-fields",
                              "externalEventId": "event-zero-1",
                              "formMode": "GENERAL_EVENT"
                            }
                            """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        String formId = objectMapper.readTree(createRes).get("id").asText();

        mockMvc.perform(put("/api/registration/admin/forms/" + formId)
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "Zero Default Fields Form",
                              "schemaJson": {"fields": []},
                              "options": [
                                {"optionType": "GENERAL", "label": "General Admission", "maxCapacity": 20}
                              ],
                              "publish": true
                            }
                            """))
                .andExpect(status().isOk());

        // Missing guardian fields when isMinorDeclared = true -> 400 Bad Request
        String invalidMinorPayload = """
            {
              "participantProfile": {},
              "answers": {},
              "signedAgreements": [
                {
                  "templateVersionId": "%s",
                  "participantId": "minor-declared-1",
                  "isMinorDeclared": true,
                  "esignConsentAccepted": true,
                  "signerName": "Guardian Name",
                  "signatureData": "Guardian Name"
                }
              ]
            }
            """.formatted(waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/zero-default-fields/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidMinorPayload))
                .andExpect(status().isBadRequest());

        // Valid guardian fields with isMinorDeclared = true and empty participantProfile -> 201 Created
        String validMinorPayload = """
            {
              "participantProfile": {},
              "answers": {},
              "signedAgreements": [
                {
                  "templateVersionId": "%s",
                  "participantId": "minor-declared-1",
                  "isMinorDeclared": true,
                  "esignConsentAccepted": true,
                  "signerName": "Guardian Name",
                  "signerRelationship": "Parent",
                  "guardianAuthorityAttested": true,
                  "signatureData": "Guardian Name"
                }
              ]
            }
            """.formatted(waiverTemplate.getId());

        mockMvc.perform(post("/api/registration/forms/zero-default-fields/submit")
                        .header("Authorization", userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validMinorPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.signedAgreements[0].isMinor").value(true))
                .andExpect(jsonPath("$.signedAgreements[0].participantName").value("Guardian Name"));
    }

    @Test
    void updateFormAcceptsJobTitleAndJobDescriptionAlias() throws Exception {
        UUID orgId = UUID.randomUUID();
        String adminToken = buildJwt("admin-jobtitle@test.com", "ADMIN", orgId);

        String createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                           {
                             "title": "Alias Test Event",
                             "slug": "alias-test-event",
                             "externalEventId": "event-alias-1",
                             "formMode": "SHIFTS_AND_ROLES"
                           }
                           """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        String formId = objectMapper.readTree(createRes).get("id").asText();

        // Send payload using "jobTitle" and "jobDescription" (without "title")
        mockMvc.perform(put("/api/registration/admin/forms/" + formId)
                        .header("Authorization", adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "2026 Volunteer Sign-up",
                              "formMode": "SHIFTS_AND_ROLES",
                              "jobs": [
                                {
                                  "jobTitle": "Seller",
                                  "jobDescription": "Sales crew booth",
                                  "shifts": [
                                    {
                                      "optionType": "SHIFT",
                                      "shiftName": "1",
                                      "feeCents": 0
                                    }
                                  ]
                                }
                              ],
                              "publish": false
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs", hasSize(1)))
                .andExpect(jsonPath("$.jobs[0].title").value("Seller"))
                .andExpect(jsonPath("$.jobs[0].jobTitle").value("Seller"))
                .andExpect(jsonPath("$.jobs[0].description").value("Sales crew booth"))
                .andExpect(jsonPath("$.jobs[0].jobDescription").value("Sales crew booth"))
                .andExpect(jsonPath("$.jobs[0].shifts[0].shiftName").value("1"));
    }

    @Test
    void formDetailsHtmlIsSanitizedPersistedAndReturnedOnAdminAndPublicEndpoints() throws Exception {
        UUID testOrgId = UUID.randomUUID();
        String testAdminToken = buildJwt("admin-details@test.com", "ADMIN", testOrgId);

        String createRes = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", testAdminToken)
                        .header("X-Org-Id", testOrgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                           {
                             "title": "Details HTML Event",
                             "slug": "details-html-event",
                             "externalEventId": "event-details-1",
                             "formMode": "SHIFTS_AND_ROLES",
                             "detailsHtml": "<h2>Welcome</h2><p>Read <a href=\\"https://example.org\\" target=\\"_blank\\">guide</a>.</p><script>alert('xss')</script>"
                           }
                           """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.detailsHtml", containsString("<h2>Welcome</h2>")))
                .andExpect(jsonPath("$.detailsHtml", containsString("rel=\"noopener noreferrer\"")))
                .andExpect(jsonPath("$.detailsHtml", not(containsString("<script>"))))
                .andReturn().getResponse().getContentAsString();

        String formId = objectMapper.readTree(createRes).get("id").asText();

        mockMvc.perform(put("/api/registration/admin/forms/" + formId)
                        .header("Authorization", testAdminToken)
                        .header("X-Org-Id", testOrgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "title": "Details HTML Event",
                              "detailsHtml": "<p>Updated <img src=\\"https://example.org/pic.png\\" alt=\\"Pic\\" onerror=\\"alert(1)\\"></p><script>evil()</script>",
                              "schemaJson": { "fields": [] },
                              "logicRulesJson": [],
                              "configJson": {},
                              "cutoffWindowsJson": [],
                              "publish": true
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.detailsHtml", containsString("<img src=\"https://example.org/pic.png\" alt=\"Pic\">")))
                .andExpect(jsonPath("$.detailsHtml", not(containsString("onerror"))))
                .andExpect(jsonPath("$.detailsHtml", not(containsString("<script>"))));

        mockMvc.perform(get("/api/registration/forms/details-html-event"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.detailsHtml", containsString("<img src=\"https://example.org/pic.png\" alt=\"Pic\">")))
                .andExpect(jsonPath("$.detailsHtml", not(containsString("<script>"))));
    }

    @Test
    void adminListForms_enforcesMultiOrgIsolationAndSuperadminAllScope() throws Exception {
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID unauthorizedOrg = UUID.randomUUID();

        RegistrationForm formA = formRepository.save(RegistrationForm.builder()
                .orgId(orgA)
                .slug("org-a-form-" + UUID.randomUUID())
                .title("Org A Form")
                .formMode(FormMode.SHIFTS_AND_ROLES)
                .eventTimezone("America/Denver")
                .isActive(true)
                .build());

        RegistrationForm formB = formRepository.save(RegistrationForm.builder()
                .orgId(orgB)
                .slug("org-b-form-" + UUID.randomUUID())
                .title("Org B Form")
                .formMode(FormMode.SHIFTS_AND_ROLES)
                .eventTimezone("America/Denver")
                .isActive(true)
                .build());

        String multiOrgAdminToken = buildJwt("multi-admin@example.com", "ADMIN", orgA + "," + orgB);
        String superAdminToken = buildJwt("superadmin@example.com", "SUPERADMIN", "");

        // Non-superadmin multi-org user with X-Org-Id: orgA -> only orgA forms
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", multiOrgAdminToken)
                        .header("X-Org-Id", orgA.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(formA.getId().toString())))
                .andExpect(jsonPath("$[*].id", not(hasItem(formB.getId().toString()))));

        // Non-superadmin multi-org user with X-Org-Id: orgB -> only orgB forms
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", multiOrgAdminToken)
                        .header("X-Org-Id", orgB.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(formB.getId().toString())))
                .andExpect(jsonPath("$[*].id", not(hasItem(formA.getId().toString()))));

        // Non-superadmin multi-org user with unauthorized org -> 403
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", multiOrgAdminToken)
                        .header("X-Org-Id", unauthorizedOrg.toString()))
                .andExpect(status().isForbidden());

        // Non-superadmin multi-org user with X-Org-Id: all -> 403
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", multiOrgAdminToken)
                        .header("X-Org-Id", "all"))
                .andExpect(status().isForbidden());

        // SUPERADMIN with X-Org-Id: all -> 200 with forms from all orgs
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", superAdminToken)
                        .header("X-Org-Id", "all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(formA.getId().toString())))
                .andExpect(jsonPath("$[*].id", hasItem(formB.getId().toString())));

        // SUPERADMIN with X-Org-Id: orgA -> 200 with only orgA forms
        mockMvc.perform(get("/api/registration/admin/forms")
                        .header("Authorization", superAdminToken)
                        .header("X-Org-Id", orgA.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(formA.getId().toString())))
                .andExpect(jsonPath("$[*].id", not(hasItem(formB.getId().toString()))));
    }

    private String buildJwt(String username, String roles, UUID orgId) {
        return buildJwt(username, roles, orgId.toString());
    }

    private String buildJwt(String username, String roles, String orgIds) {
        long now = System.currentTimeMillis();
        Key key = Keys.hmacShaKeyFor("your-256-bit-secret-your-256-bit-secret".getBytes());
        return "Bearer " + Jwts.builder()
                .setSubject(username)
                .claim("roles", roles)
                .claim("orgIds", orgIds)
                .setIssuedAt(new Date(now))
                .setExpiration(new Date(now + 3600000))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }
}
