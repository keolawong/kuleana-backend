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
    void tournamentRankCategoriesAndEventSelectionRoundTripAdminAndPublic() throws Exception {
        UUID formId = createTournamentForm("tkd-open-2026", "TKD Open 2026");

        String savePayload = """
            {
              "title": "TKD Open 2026",
              "publish": true,
              "schemaJson": { "fields": [] },
              "logicRulesJson": [],
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow", "Green", "Blue", "Red"] },
                { "name": "Black Belt", "ranks": ["1st Dan", "2nd Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "description": "Olympic-style sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Black Belt", "Color Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Cadet Fin",
                      "feeCents": 6500,
                      "metadataJson": {
                        "weight": "-37 kg",
                        "minAge": 12,
                        "maxAge": 14,
                        "rankMode": "RANK_RANGE",
                        "minRank": "Green",
                        "maxRank": "1st Dan",
                        "height": "145-160 cm",
                        "hoguSize": "#2",
                        "pss": "Daedo"
                      }
                    },
                    {
                      "optionType": "GENERAL",
                      "label": "Open Division",
                      "metadataJson": {
                        "rankMode": "NONE"
                      }
                    }
                  ]
                },
                {
                  "title": "Poomsae",
                  "rankSelectionMode": "RANKS",
                  "ranks": ["2nd Dan", "Red", "1st Dan"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Senior Individual",
                      "metadataJson": {
                        "rankMode": "RANK_RANGE",
                        "minRank": "Red",
                        "maxRank": "2nd Dan"
                      }
                    }
                  ]
                }
              ]
            }
            """;

        // Admin PUT save & publish response
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(savePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rankCategories", hasSize(2)))
                .andExpect(jsonPath("$.rankCategories[0].name", is("Color Belt")))
                .andExpect(jsonPath("$.rankCategories[0].ranks", contains("White", "Yellow", "Green", "Blue", "Red")))
                .andExpect(jsonPath("$.rankCategories[1].name", is("Black Belt")))
                .andExpect(jsonPath("$.rankCategories[1].ranks", contains("1st Dan", "2nd Dan")))
                .andExpect(jsonPath("$.jobs", hasSize(2)))
                // Job 0: CATEGORIES mode preserves tournament order
                .andExpect(jsonPath("$.jobs[0].title", is("Sparring")))
                .andExpect(jsonPath("$.jobs[0].rankSelectionMode", is("CATEGORIES")))
                .andExpect(jsonPath("$.jobs[0].rankClasses", contains("Color Belt", "Black Belt")))
                .andExpect(jsonPath("$.jobs[0].ranks", contains("White", "Yellow", "Green", "Blue", "Red", "1st Dan", "2nd Dan")))
                .andExpect(jsonPath("$.jobs[0].rankCategories", hasSize(2)))
                .andExpect(jsonPath("$.jobs[0].shifts", hasSize(2)))
                .andExpect(jsonPath("$.jobs[0].shifts[0].label", is("Cadet Fin")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].minAge", is(12)))
                .andExpect(jsonPath("$.jobs[0].shifts[0].maxAge", is(14)))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.minRank", is("Green")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.maxRank", is("1st Dan")))
                .andExpect(jsonPath("$.jobs[0].shifts[1].label", is("Open Division")))
                // Job 1: RANKS mode preserves tournament order, rankClasses is empty, rankCategories is grouped subset
                .andExpect(jsonPath("$.jobs[1].title", is("Poomsae")))
                .andExpect(jsonPath("$.jobs[1].rankSelectionMode", is("RANKS")))
                .andExpect(jsonPath("$.jobs[1].rankClasses", empty()))
                .andExpect(jsonPath("$.jobs[1].ranks", contains("Red", "1st Dan", "2nd Dan")))
                .andExpect(jsonPath("$.jobs[1].rankCategories", hasSize(2)))
                .andExpect(jsonPath("$.jobs[1].rankCategories[0].name", is("Color Belt")))
                .andExpect(jsonPath("$.jobs[1].rankCategories[0].ranks", contains("Red")))
                .andExpect(jsonPath("$.jobs[1].rankCategories[1].name", is("Black Belt")))
                .andExpect(jsonPath("$.jobs[1].rankCategories[1].ranks", contains("1st Dan", "2nd Dan")));

        // Admin GET detail
        mockMvc.perform(get("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rankCategories", hasSize(2)))
                .andExpect(jsonPath("$.jobs[0].rankSelectionMode", is("CATEGORIES")))
                .andExpect(jsonPath("$.jobs[1].rankSelectionMode", is("RANKS")));

        // Public GET by slug
        mockMvc.perform(get("/api/registration/forms/{slug}", "tkd-open-2026"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rankCategories", hasSize(2)))
                .andExpect(jsonPath("$.rankCategories[0].name", is("Color Belt")))
                .andExpect(jsonPath("$.jobs", hasSize(2)))
                .andExpect(jsonPath("$.jobs[0].rankSelectionMode", is("CATEGORIES")))
                .andExpect(jsonPath("$.jobs[0].rankClasses", contains("Color Belt", "Black Belt")))
                .andExpect(jsonPath("$.jobs[1].rankSelectionMode", is("RANKS")))
                .andExpect(jsonPath("$.jobs[1].ranks", contains("Red", "1st Dan", "2nd Dan")));
    }

    @Test
    void tournamentValidationRejectsEmptyOrDuplicateRankCategoriesAndRanks() throws Exception {
        UUID formId = createTournamentForm("tkd-invalid-tournament-ranks", "TKD Invalid Tournament Ranks");

        // Empty rankCategories
        String emptyCategories = """
            {
              "title": "TKD Invalid Tournament Ranks",
              "publish": false,
              "rankCategories": []
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(emptyCategories))
                .andExpect(status().isBadRequest());

        // Duplicate category name (case-insensitive)
        String duplicateCategory = """
            {
              "title": "TKD Invalid Tournament Ranks",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White"] },
                { "name": "color belt", "ranks": ["Yellow"] }
              ]
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(duplicateCategory))
                .andExpect(status().isBadRequest());

        // Category referencing a rank not in Tournament ranks should be rejected
        String unknownRankInCategory = """
            {
              "title": "TKD Invalid Tournament Ranks",
              "publish": false,
              "ranks": ["White", "Yellow"],
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Green"] }
              ]
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unknownRankInCategory))
                .andExpect(status().isBadRequest());
    }

    @Test
    void tournamentRanksSeparateFromCategoriesAllowSharedRanksAndPerEventGrouping() throws Exception {
        UUID formId = createTournamentForm("tkd-shared-ranks-2026", "TKD Shared Ranks 2026");

        String savePayload = """
            {
              "title": "TKD Shared Ranks 2026",
              "publish": true,
              "schemaJson": { "fields": [] },
              "logicRulesJson": [],
              "ranks": ["White", "Yellow", "Green", "Blue", "Red", "red", "1st Dan", "2nd Dan"],
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow", "Green", "Blue", "Red"] },
                { "name": "Advanced", "ranks": ["Red", "1st Dan", "2nd Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankCategories": [
                    { "name": "Color Belt", "ranks": ["Blue", "Red"] },
                    { "name": "Advanced", "ranks": ["1st Dan", "2nd Dan"] }
                  ],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Senior Sparring",
                      "metadataJson": {
                        "rankMode": "RANK_RANGE",
                        "minRank": "Blue",
                        "maxRank": "2nd Dan"
                      }
                    }
                  ]
                },
                {
                  "title": "Poomsae",
                  "rankSelectionMode": "CATEGORIES",
                  "rankCategories": [
                    { "name": "Color Belt", "ranks": ["White", "Yellow", "Green"] },
                    { "name": "Advanced", "ranks": ["Red", "1st Dan"] }
                  ],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Advanced Forms",
                      "metadataJson": {
                        "rankMode": "RANK_RANGE",
                        "minRank": "Red",
                        "maxRank": "1st Dan"
                      }
                    }
                  ]
                }
              ]
            }
            """;

        // Admin PUT response
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(savePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ranks", contains("White", "Yellow", "Green", "Blue", "Red", "1st Dan", "2nd Dan")))
                .andExpect(jsonPath("$.rankCategories", hasSize(2)))
                .andExpect(jsonPath("$.rankCategories[0].ranks", contains("White", "Yellow", "Green", "Blue", "Red")))
                .andExpect(jsonPath("$.rankCategories[1].ranks", contains("Red", "1st Dan", "2nd Dan")))
                // Event 0 grouped Red into Color Belt
                .andExpect(jsonPath("$.jobs[0].ranks", contains("Blue", "Red", "1st Dan", "2nd Dan")))
                .andExpect(jsonPath("$.jobs[0].rankCategories[0].ranks", contains("Blue", "Red")))
                .andExpect(jsonPath("$.jobs[0].rankCategories[1].ranks", contains("1st Dan", "2nd Dan")))
                // Event 1 grouped Red into Advanced
                .andExpect(jsonPath("$.jobs[1].ranks", contains("White", "Yellow", "Green", "Red", "1st Dan")))
                .andExpect(jsonPath("$.jobs[1].rankCategories[0].ranks", contains("White", "Yellow", "Green")))
                .andExpect(jsonPath("$.jobs[1].rankCategories[1].ranks", contains("Red", "1st Dan")));

        // Admin GET detail returns ranks
        mockMvc.perform(get("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ranks", contains("White", "Yellow", "Green", "Blue", "Red", "1st Dan", "2nd Dan")));

        // Public GET returns ranks
        mockMvc.perform(get("/api/registration/forms/{slug}", "tkd-shared-ranks-2026"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ranks", contains("White", "Yellow", "Green", "Blue", "Red", "1st Dan", "2nd Dan")));

        // Division minRank/maxRank ordering uses the Tournament ranks ladder (Red is after Blue, even if placed in an earlier category)
        String invertedByLadderPayload = """
            {
              "title": "TKD Shared Ranks 2026",
              "publish": false,
              "ranks": ["White", "Yellow", "Green", "Blue", "Red", "1st Dan"],
              "rankCategories": [
                { "name": "Advanced", "ranks": ["Red", "1st Dan"] },
                { "name": "Color Belt", "ranks": ["White", "Yellow", "Green", "Blue"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Advanced", "Color Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Inverted Ladder",
                      "metadataJson": {
                        "rankMode": "RANK_RANGE",
                        "minRank": "Red",
                        "maxRank": "Blue"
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
                        .content(invertedByLadderPayload))
                .andExpect(status().isBadRequest());
    }

    @Test
    void eventRejectsEmptyOrUnknownCategoryOrRankSelection() throws Exception {
        UUID formId = createTournamentForm("tkd-invalid-event-ranks", "TKD Invalid Event Ranks");

        // CATEGORIES mode with empty selection
        String emptyCategoriesEvent = """
            {
              "title": "TKD Invalid Event Ranks",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": [],
                  "shifts": [{ "optionType": "GENERAL", "label": "Div 1" }]
                }
              ]
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(emptyCategoriesEvent))
                .andExpect(status().isBadRequest());

        // RANKS mode with empty selection
        String emptyRanksEvent = """
            {
              "title": "TKD Invalid Event Ranks",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "RANKS",
                  "ranks": [],
                  "shifts": [{ "optionType": "GENERAL", "label": "Div 1" }]
                }
              ]
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(emptyRanksEvent))
                .andExpect(status().isBadRequest());

        // Unknown category
        String unknownCategoryEvent = """
            {
              "title": "TKD Invalid Event Ranks",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Black Belt"],
                  "shifts": [{ "optionType": "GENERAL", "label": "Div 1" }]
                }
              ]
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unknownCategoryEvent))
                .andExpect(status().isBadRequest());

        // Unknown rank in RANKS mode
        String unknownRankEvent = """
            {
              "title": "TKD Invalid Event Ranks",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "RANKS",
                  "ranks": ["1st Dan"],
                  "shifts": [{ "optionType": "GENERAL", "label": "Div 1" }]
                }
              ]
            }
            """;
        mockMvc.perform(put("/api/registration/admin/forms/{formId}", formId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unknownRankEvent))
                .andExpect(status().isBadRequest());
    }

    @Test
    void divisionRankRangeSupportsSingleBoundEqualBoundsCrossCategoryAndRejectsInvalid() throws Exception {
        UUID formId = createTournamentForm("tkd-div-rank-range", "TKD Division Rank Range");

        // Valid: single bound (minRank only), single bound (maxRank only), and minRank == maxRank
        String validRangesPayload = """
            {
              "title": "TKD Division Rank Range",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow", "Green"] },
                { "name": "Black Belt", "ranks": ["1st Dan", "2nd Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Color Belt", "Black Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Yellow and Up",
                      "metadataJson": { "rankMode": "RANK_RANGE", "minRank": "Yellow" }
                    },
                    {
                      "optionType": "GENERAL",
                      "label": "Up to 1st Dan",
                      "metadataJson": { "rankMode": "RANK_RANGE", "maxRank": "1st Dan" }
                    },
                    {
                      "optionType": "GENERAL",
                      "label": "2nd Dan Only",
                      "metadataJson": { "rankMode": "RANK_RANGE", "minRank": "2nd Dan", "maxRank": "2nd Dan" }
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
                        .content(validRangesPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].shifts", hasSize(3)));

        // Inverted minRank > maxRank
        String invertedRankRange = """
            {
              "title": "TKD Division Rank Range",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow", "Green"] },
                { "name": "Black Belt", "ranks": ["1st Dan", "2nd Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Color Belt", "Black Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Inverted",
                      "metadataJson": { "minRank": "1st Dan", "maxRank": "Green" }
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
                        .content(invertedRankRange))
                .andExpect(status().isBadRequest());

        // Rank outside event's eligible ranks
        String rankOutsideEvent = """
            {
              "title": "TKD Division Rank Range",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow", "Green"] },
                { "name": "Black Belt", "ranks": ["1st Dan", "2nd Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Black Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Outside Event",
                      "metadataJson": { "minRank": "White", "maxRank": "1st Dan" }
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
                        .content(rankOutsideEvent))
                .andExpect(status().isBadRequest());
    }

    @Test
    void divisionCategoryRangeValidatesAgainstEventModeAndOrder() throws Exception {
        UUID formId = createTournamentForm("tkd-div-cat-range", "TKD Division Category Range");

        // Valid category range on CATEGORIES event
        String validCatRange = """
            {
              "title": "TKD Division Category Range",
              "publish": false,
              "rankCategories": [
                { "name": "Novice", "ranks": ["White", "Yellow"] },
                { "name": "Intermediate", "ranks": ["Green", "Blue"] },
                { "name": "Black Belt", "ranks": ["1st Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Novice", "Intermediate", "Black Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Color Belts",
                      "metadataJson": {
                        "rankMode": "CATEGORY_RANGE",
                        "minRankCategory": "Novice",
                        "maxRankCategory": "Intermediate"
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
                        .content(validCatRange))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.minRankCategory", is("Novice")))
                .andExpect(jsonPath("$.jobs[0].shifts[0].metadataJson.maxRankCategory", is("Intermediate")));

        // Reject category range when event is in RANKS mode
        String catRangeOnRanksEvent = """
            {
              "title": "TKD Division Category Range",
              "publish": false,
              "rankCategories": [
                { "name": "Novice", "ranks": ["White", "Yellow"] },
                { "name": "Black Belt", "ranks": ["1st Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "RANKS",
                  "ranks": ["White", "1st Dan"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Invalid Cat Range",
                      "metadataJson": {
                        "rankMode": "CATEGORY_RANGE",
                        "minRankCategory": "Novice",
                        "maxRankCategory": "Black Belt"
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
                        .content(catRangeOnRanksEvent))
                .andExpect(status().isBadRequest());

        // Reject inverted minRankCategory > maxRankCategory
        String invertedCatRange = """
            {
              "title": "TKD Division Category Range",
              "publish": false,
              "rankCategories": [
                { "name": "Novice", "ranks": ["White", "Yellow"] },
                { "name": "Black Belt", "ranks": ["1st Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Novice", "Black Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Inverted Cat Range",
                      "metadataJson": {
                        "minRankCategory": "Black Belt",
                        "maxRankCategory": "Novice"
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
                        .content(invertedCatRange))
                .andExpect(status().isBadRequest());
    }

    @Test
    void tournamentDivisionLegacyRankCategoryRejectsRankOutsideSelectedCategory() throws Exception {
        UUID formId = createTournamentForm("tkd-invalid-div-rank", "TKD Invalid Division Rank");

        String wrongCategoryRankPayload = """
            {
              "title": "TKD Invalid Division Rank",
              "publish": false,
              "rankCategories": [
                { "name": "Color Belt", "ranks": ["White", "Yellow"] },
                { "name": "Black Belt", "ranks": ["1st Dan"] }
              ],
              "jobs": [
                {
                  "title": "Sparring",
                  "rankSelectionMode": "CATEGORIES",
                  "rankClasses": ["Color Belt", "Black Belt"],
                  "shifts": [
                    {
                      "optionType": "GENERAL",
                      "label": "Mismatched Rank Division",
                      "metadataJson": {
                        "rankCategory": "Black Belt",
                        "ranks": ["White"]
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
                        .content(wrongCategoryRankPayload))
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
