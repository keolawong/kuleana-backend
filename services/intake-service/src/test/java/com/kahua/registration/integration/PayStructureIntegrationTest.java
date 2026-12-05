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
import java.util.Date;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class PayStructureIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    private MockMvc mockMvc;
    private UUID orgId;
    private String adminToken;
    private String userToken;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        orgId = UUID.randomUUID();
        adminToken = buildJwt("admin@example.com", "ADMIN", orgId);
        userToken = buildJwt("competitor@example.com", "USER", orgId);
    }

    @Test
    void fullPayStructureLifecycleQuoteRepeatRegistrationAndStandaloneMerchandise() throws Exception {
        String slug = "pay-structure-open-" + UUID.randomUUID().toString().substring(0, 6);
        String createPayload = """
            {
              "title": "Pay Structure Open",
              "slug": "%s",
              "formMode": "COMPETITION_CATEGORIES",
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

        // Fetch draft versionId
        MvcResult detailRes = mockMvc.perform(get("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andReturn();
        UUID draftVersionId = UUID.fromString(objectMapper.readTree(detailRes.getResponse().getContentAsString()).get("activeVersionId").asText());

        // 1. Create Tiered Sub-Operation ($100 1st event, $20 additional)
        String subOpPayload = """
            {
              "name": "Championship Divisions",
              "description": "1st event $100, additional $20",
              "isDefault": true,
              "sortOrder": 0,
              "payStructureType": "TIERED",
              "firstEventFeeCents": 10000,
              "additionalEventFeeCents": 2000
            }
            """;
        MvcResult subOpRes = mockMvc.perform(post("/api/registration/admin/forms/{formId}/versions/{versionId}/sub-operations", formId, draftVersionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subOpPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.payStructureType", is("TIERED")))
                .andExpect(jsonPath("$.firstEventFeeCents", is(10000)))
                .andExpect(jsonPath("$.additionalEventFeeCents", is(2000)))
                .andReturn();
        UUID subOpId = UUID.fromString(objectMapper.readTree(subOpRes.getResponse().getContentAsString()).get("id").asText());

        // 2. Add Sub-Op Fee ($5) and Operation Fee ($3)
        mockMvc.perform(post("/api/registration/admin/forms/{formId}/versions/{versionId}/fees", formId, draftVersionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "subOperationId": "%s",
                              "name": "Division Facility Fee",
                              "feeType": "FLAT",
                              "amountCents": 500,
                              "applyScope": "PER_SUB_OP",
                              "isActive": true
                            }
                            """.formatted(subOpId)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/registration/admin/forms/{formId}/versions/{versionId}/fees", formId, draftVersionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "name": "Platform Fee",
                              "feeType": "FLAT",
                              "amountCents": 300,
                              "applyScope": "PER_ORDER",
                              "isActive": true
                            }
                            """))
                .andExpect(status().isCreated());

        // 3. Add Operation Merchandise ($25, taxable)
        MvcResult merchRes = mockMvc.perform(post("/api/registration/admin/forms/{formId}/versions/{versionId}/merchandise", formId, draftVersionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "name": "Tournament Hoodie",
                              "priceCents": 2500,
                              "isTaxable": true,
                              "isActive": true
                            }
                            """))
                .andExpect(status().isCreated())
                .andReturn();
        UUID merchId = UUID.fromString(objectMapper.readTree(merchRes.getResponse().getContentAsString()).get("id").asText());

        // 4. Configure Separate Taxes (5% events, 10% merch)
        mockMvc.perform(put("/api/registration/admin/forms/{formId}/versions/{versionId}/tax-config", formId, draftVersionId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                              "eventsTaxEnabled": true,
                              "eventsTaxBps": 500,
                              "eventsTaxLabel": "Event Tax",
                              "merchTaxEnabled": true,
                              "merchTaxBps": 1000,
                              "merchTaxLabel": "Merch Sales Tax"
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventsTaxBps", is(500)))
                .andExpect(jsonPath("$.merchTaxBps", is(1000)));

        // 5. Save jobs/events linked to subOperationId & publish
        String publishPayload = """
            {
              "title": "Pay Structure Open",
              "publish": true,
              "schemaJson": { "fields": [] },
              "logicRulesJson": [],
              "ranks": ["White", "Black"],
              "rankCategories": [{ "name": "All", "ranks": ["White", "Black"] }],
              "jobs": [
                {
                  "title": "Forms",
                  "rankSelectionMode": "RANKS",
                  "ranks": ["White", "Black"],
              "rankCategories": [{ "name": "All", "ranks": ["White", "Black"] }],
                  "subOperationId": "%s",
                  "shifts": [
                    { "optionType": "GENERAL", "label": "Forms Division", "subOperationId": "%s" }
                  ]
                },
                {
                  "title": "Sparring",
                  "rankSelectionMode": "RANKS",
                  "ranks": ["White", "Black"],
              "rankCategories": [{ "name": "All", "ranks": ["White", "Black"] }],
                  "subOperationId": "%s",
                  "shifts": [
                    { "optionType": "GENERAL", "label": "Sparring Division", "subOperationId": "%s" }
                  ]
                }
              ]
            }
            """.formatted(subOpId, subOpId, subOpId, subOpId);

        MvcResult pubRes = mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(publishPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subOperations", hasSize(1)))
                .andExpect(jsonPath("$.fees", hasSize(2)))
                .andExpect(jsonPath("$.merchandise", hasSize(1)))
                .andReturn();

        // Fetch published public form (v1) to get published option IDs and merchandise ID
        MvcResult publicFormRes = mockMvc.perform(get("/api/registration/forms/{slug}", slug)
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subOperations", hasSize(1)))
                .andExpect(jsonPath("$.fees", hasSize(2)))
                .andExpect(jsonPath("$.merchandise", hasSize(1)))
                .andReturn();

        JsonNode pubJson = objectMapper.readTree(publicFormRes.getResponse().getContentAsString());
        String optFormsId = pubJson.get("jobs").get(0).get("shifts").get(0).get("id").asText();
        String optSparringId = pubJson.get("jobs").get(1).get("shifts").get(0).get("id").asText();
        String pubMerchId = pubJson.get("merchandise").get(0).get("id").asText();

        // 6. Public quote for 2 events + 1 hoodie:
        // Events: $100 + $20 = $120 (12000), Sub-op fee: $5 (500), Merch: $25 (2500), Op fee: $3 (300)
        // Event tax: 5% of (12000 + 500) = 625, Merch tax: 10% of 2500 = 250
        // Grand total: 12000 + 500 + 2500 + 300 + 625 + 250 = 16175
        String quotePayload = """
            {
              "selectedOptionIds": ["%s", "%s"],
              "merchandiseItems": [{ "merchandiseId": "%s", "quantity": 1 }]
            }
            """.formatted(optFormsId, optSparringId, pubMerchId);

        mockMvc.perform(post("/api/registration/forms/{slug}/quote", slug)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(quotePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventsSubtotalCents", is(12000)))
                .andExpect(jsonPath("$.subOpFeesSubtotalCents", is(500)))
                .andExpect(jsonPath("$.merchSubtotalCents", is(2500)))
                .andExpect(jsonPath("$.operationFeesSubtotalCents", is(300)))
                .andExpect(jsonPath("$.eventsTaxCents", is(625)))
                .andExpect(jsonPath("$.merchTaxCents", is(250)))
                .andExpect(jsonPath("$.grandTotalCents", is(16175)));

        // 7. Submit 1st event only (Forms = $100)
        String submit1Payload = """
            {
              "answers": { "rank": "Black" },
              "selectedOptionIds": ["%s"],
              "merchandiseItems": []
            }
            """.formatted(optFormsId);

        mockMvc.perform(post("/api/registration/forms/{slug}/submit", slug)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submit1Payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus", is("PENDING")))
                .andExpect(jsonPath("$.pricingBreakdown.eventsSubtotalCents", is(10000)));

        // 8. Repeat Registration Memory: same user quotes 2nd event (Sparring) -> charged $20 (additional rate)!
        String quote2Payload = """
            {
              "selectedOptionIds": ["%s"],
              "merchandiseItems": []
            }
            """.formatted(optSparringId);

        mockMvc.perform(post("/api/registration/forms/{slug}/quote", slug)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(quote2Payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subOperations[0].priorEventCount", is(1)))
                .andExpect(jsonPath("$.eventsSubtotalCents", is(2000)));

        // 9. Standalone Merchandise Order (0 events, 2 hoodies = $50 + $3 op fee + $5 merch tax = $58)
        String merchOnlySubmit = """
            {
              "answers": { "rank": "Black" },
              "selectedOptionIds": [],
              "merchandiseItems": [{ "merchandiseId": "%s", "quantity": 2 }]
            }
            """.formatted(pubMerchId);

        mockMvc.perform(post("/api/registration/forms/{slug}/submit", slug)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(merchOnlySubmit))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus", is("PENDING")))
                .andExpect(jsonPath("$.totalFeeCents", is(5800)))
                .andExpect(jsonPath("$.merchandiseItems", hasSize(1)));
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
