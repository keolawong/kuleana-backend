package com.kahua.registration.integration;

import tools.jackson.databind.ObjectMapper;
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
import java.util.Date;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class TournamentEventDivisionIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    private MockMvc mockMvc;
    private UUID orgId;
    private String adminToken;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
        orgId = UUID.randomUUID();
        adminToken = buildJwt("admin@example.com", "ADMIN", orgId);
    }

    @Test
    void tournamentEventParentAndDivisionChildWithOptionalCriteriaRoundTrips() throws Exception {
        UUID formId = createTournamentForm("tkd-open-2026", "TKD Open 2026");

        String savePayload = """
            {
              "title": "TKD Open 2026",
              "publish": true,
              "schemaJson": { "fields": [] },
              "logicRulesJson": [],
              "jobs": [
                {
                  "title": "Sparring",
                  "description": "Olympic-style sparring",
                  "ranks": ["White", "Yellow", "Green", "Blue", "Red", "Black"],
                  "rankClasses": ["Novice", "Intermediate", "World Class"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Cadet Fin",
                      "feeCents": 6500,
                      "metadataJson": {
                        "weight": "-37 kg",
                        "minAge": 12,
                        "maxAge": 14,
                        "ranks": ["Red", "Black"],
                        "rankClass": "World Class",
                        "height": "145-160 cm",
                        "hoguSize": "#2",
                        "pss": "Daedo"
                      }
                    },
                    {
                      "optionType": "GENERAL",
                      "label": "Open Division",
                      "metadataJson": {}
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
                .andExpect(jsonPath("$.jobs", hasSize(1)))
                .andExpect(jsonPath("$.jobs[0].title", is("Sparring")))
                .andExpect(jsonPath("$.jobs[0].ranks", contains("White", "Yellow", "Green", "Blue", "Red", "Black")))
                .andExpect(jsonPath("$.jobs[0].rankClasses", contains("Novice", "Intermediate", "World Class")))
                .andExpect(jsonPath("$.jobs[0].shifts", hasSize(2)))
                .andExpect(jsonPath("$.jobs[0].shifts[0].label", is("Cadet Fin")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].minAge", is(12)))
                .andExpect(jsonPath("$.jobs[0].shifts[0].maxAge", is(14)))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.weight", is("-37 kg")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.rankClass", is("World Class")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.height", is("145-160 cm")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.hoguSize", is("#2")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.pss", is("Daedo")))
                .andExpect(jsonPath("$.jobs[0].shifts[1].label", is("Open Division")));
    }

    @Test
    void tournamentEventRequiresRanksAndRankClasses() throws Exception {
        UUID formId = createTournamentForm("tkd-missing-ranks", "TKD Missing Ranks");

        String missingRanksPayload = """
            {
              "title": "TKD Missing Ranks",
              "publish": false,
              "jobs": [
                {
                  "title": "Poomsae",
                  "ranks": [],
                  "rankClasses": ["World Class"],
                  "shifts": [{ "optionType": "GENERAL", "label": "Cadet Individual" }]
                }
              ]
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingRanksPayload))
                .andExpect(status().isBadRequest());

        String missingRankClassesPayload = """
            {
              "title": "TKD Missing Ranks",
              "publish": false,
              "jobs": [
                {
                  "title": "Poomsae",
                  "ranks": ["Black"],
                  "rankClasses": [],
                  "shifts": [{ "optionType": "GENERAL", "label": "Cadet Individual" }]
                }
              ]
            }
            """;

        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingRankClassesPayload))
                .andExpect(status().isBadRequest());
    }

    @Test
    void tournamentDivisionRejectsRankOrClassNotInParentEvent() throws Exception {
        UUID formId = createTournamentForm("tkd-invalid-div-rank", "TKD Invalid Division Rank");

        String invalidRankPayload = """
            {
              "title": "TKD Invalid Division Rank",
              "publish": false,
              "jobs": [
                {
                  "title": "Sparring",
                  "ranks": ["Red", "Black"],
                  "rankClasses": ["World Class"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Invalid Rank Division",
                      "metadataJson": {
                        "ranks": ["White"],
                        "rankClass": "World Class"
                      }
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
                        .content(invalidRankPayload))
                .andExpect(status().isBadRequest());
    }

    private UUID createTournamentForm(String slug, String title) throws Exception {
        String payload = """
            {
              "title": "%s",
              "slug": "%s",
              "formMode": "COMPETITION_CATEGORIES",
              "externalEventId": "EVT-%s",
              "eventTimezone": "America/Denver",
              "isActive": true
            }
            """.formatted(title, slug, slug);
        MvcResult res = mockMvc.perform(post("/api/registration/admin/forms")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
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
