package com.kahua.registration.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class ConditionalLogicEvaluatorTest {

    private ObjectMapper objectMapper;
    private ConditionalLogicEvaluator evaluator;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().findAndAddModules().build();
        Clock fixedClock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC);
        evaluator = new ConditionalLogicEvaluator(objectMapper, fixedClock);
    }

    @Test
    void evaluatesOperatorsAndStripsHiddenAndAdminOnlyFields() throws Exception {
        JsonNode schema = objectMapper.readTree("""
            {
              "fields": [
                {"id": "role", "label": "Role", "required": true, "visibility": "PUBLIC"},
                {"id": "dietary", "label": "Dietary", "required": true, "visibility": "PUBLIC"},
                {"id": "tshirtSize", "label": "T-Shirt Size", "required": true, "visibility": "PUBLIC"},
                {"id": "guardianNote", "label": "Guardian Note", "required": true, "visibility": "PUBLIC"},
                {"id": "beltRank", "label": "Belt Rank", "required": false, "visibility": "PUBLIC"},
                {"id": "weight", "label": "Weight", "required": false, "visibility": "PUBLIC"},
                {"id": "bgCheck", "label": "Background Check", "required": false, "visibility": "ADMIN_ONLY"}
              ]
            }
            """);

        JsonNode rules = objectMapper.readTree("""
            [
              {
                "targetFieldId": "tshirtSize",
                "action": "SHOW",
                "match": "ALL",
                "conditions": [
                  {"field": "role", "operator": "in", "value": ["VOLUNTEER", "CAPTAIN"]},
                  {"field": "dietary", "operator": "notEquals", "value": "NONE"}
                ]
              },
              {
                "targetFieldId": "guardianNote",
                "action": "SHOW",
                "match": "ALL",
                "conditions": [
                  {"field": "participant.dob", "operator": "ageAtEventDate", "comparator": "lt", "value": 18}
                ]
              },
              {
                "targetFieldId": "beltRank",
                "action": "SHOW",
                "match": "ALL",
                "conditions": [
                  {"field": "tags", "operator": "contains", "value": "sparring"},
                  {"field": "weight", "operator": "greaterThan", "value": 100}
                ]
              }
            ]
            """);

        JsonNode config = objectMapper.readTree("""
            {"eventStartDate": "2026-10-03", "ageCutoffStrategy": "EVENT_START_DATE"}
            """);

        JsonNode profile = objectMapper.readTree("""
            {"firstName": "Maya", "lastName": "Lin", "dob": "2000-05-01"}
            """);

        // Adult (26 at event), role=SPECTATOR -> tshirtSize & guardianNote hidden even if stale values sent
        JsonNode answers = objectMapper.readTree("""
            {
              "role": "SPECTATOR",
              "dietary": "VEGAN",
              "tshirtSize": "L",
              "guardianNote": "stale",
              "tags": ["sparring"],
              "weight": 135,
              "bgCheck": "PASSED"
            }
            """);

        ConditionalLogicEvaluator.EvaluationResult result = evaluator.evaluateAndSanitize(
                schema, rules, config, "America/Denver", profile, answers, true);

        assertFalse(result.visibleFieldIds().contains("tshirtSize"));
        assertFalse(result.visibleFieldIds().contains("guardianNote"));
        assertFalse(result.visibleFieldIds().contains("bgCheck"));
        assertTrue(result.visibleFieldIds().contains("beltRank"));

        // Stale Data Rule & ADMIN_ONLY stripping
        assertNull(result.sanitizedAnswers().get("tshirtSize"));
        assertNull(result.sanitizedAnswers().get("guardianNote"));
        assertNull(result.sanitizedAnswers().get("bgCheck"));
        assertEquals("SPECTATOR", result.sanitizedAnswers().get("role").asText());
    }

    @Test
    void enforcesRequiredOnlyOnVisibleFields_DeadlockRule() throws Exception {
        JsonNode schema = objectMapper.readTree("""
            {
              "fields": [
                {"id": "role", "label": "Role", "required": true, "visibility": "PUBLIC"},
                {"id": "guardianNote", "label": "Guardian Note", "required": true, "visibility": "PUBLIC"}
              ]
            }
            """);

        JsonNode rules = objectMapper.readTree("""
            [
              {
                "targetFieldId": "guardianNote",
                "action": "SHOW",
                "conditions": [
                  {"field": "participant.dob", "operator": "ageAtEventDate", "comparator": "lt", "value": 18}
                ]
              }
            ]
            """);

        JsonNode config = objectMapper.readTree("""
            {"eventStartDate": "2026-10-03", "ageCutoffStrategy": "CALENDAR_YEAR_END"}
            """);

        // Minor: born 2010-01-01 -> age 16 on 2026-12-31 -> guardianNote becomes visible & required
        JsonNode minorProfile = objectMapper.readTree("""
            {"dob": "2010-01-01"}
            """);
        JsonNode answers = objectMapper.readTree("""
            {"role": "COMPETITOR"}
            """);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                evaluator.evaluateAndSanitize(schema, rules, config, "America/Denver", minorProfile, answers, true));
        assertEquals(400, ex.getStatusCode().value());
    }

    @Test
    void stripsAdminOnlyFieldsFromSchema() throws Exception {
        JsonNode schema = objectMapper.readTree("""
            {
              "fields": [
                {"id": "shirt", "visibility": "PUBLIC"},
                {"id": "internalNotes", "visibility": "ADMIN_ONLY"}
              ]
            }
            """);

        JsonNode stripped = evaluator.stripAdminOnlyFieldsFromSchema(schema);
        assertEquals(1, stripped.get("fields").size());
        assertEquals("shirt", stripped.get("fields").get(0).get("id").asText());
    }

    @Test
    void enforcesRoleVisibilityUnionAndSkipsRequiredForHiddenFields() throws Exception {
        JsonNode schema = objectMapper.readTree("""
            {
              "fields": [
                {"id": "shirtSize", "label": "Shirt Size", "required": true},
                {"id": "crewBadge", "label": "Crew Badge", "required": true, "visibleToRoles": ["CREW", "CAPTAIN"]},
                {"id": "vipLounge", "label": "VIP Lounge", "required": true, "visibleToRoles": ["VIP"]},
                {"id": "dob", "label": "Date of Birth", "type": "date", "required": true}
              ]
            }
            """);

        JsonNode answers = objectMapper.readTree("""
            {
              "shirtSize": "M",
              "vipLounge": "YES",
              "dob": "1995-04-12"
            }
            """);

        // Active role = CAPTAIN -> shirtSize (all), crewBadge (matches CAPTAIN), dob (all) are visible; vipLounge is hidden
        // crewBadge is required and missing -> 400
        ResponseStatusException missingRequired = assertThrows(ResponseStatusException.class, () ->
                evaluator.evaluateAndSanitize(
                        schema, null, null, "America/Denver", null, answers, true, java.util.List.of("CAPTAIN")));
        assertEquals(400, missingRequired.getStatusCode().value());

        // Active role = GENERAL -> crewBadge and vipLounge are both hidden, so required check on them is skipped and stale vipLounge is stripped
        ConditionalLogicEvaluator.EvaluationResult result = evaluator.evaluateAndSanitize(
                schema, null, null, "America/Denver", null, answers, true, java.util.List.of("GENERAL"));
        assertTrue(result.visibleFieldIds().contains("shirtSize"));
        assertTrue(result.visibleFieldIds().contains("dob"));
        assertFalse(result.visibleFieldIds().contains("crewBadge"));
        assertFalse(result.visibleFieldIds().contains("vipLounge"));
        assertFalse(result.sanitizedAnswers().has("vipLounge"));
    }

    @Test
    void complianceGuardrailRejectsRoleRestrictionOnDobAndAgeFields() throws Exception {
        JsonNode dobIdSchema = objectMapper.readTree("""
            {"fields": [{"id": "dateOfBirth", "type": "date", "visibleToRoles": ["VIP"]}]}
            """);
        ResponseStatusException ex1 = assertThrows(ResponseStatusException.class, () ->
                evaluator.validateRoleVisibilityGuardrails(dobIdSchema, null));
        assertEquals(400, ex1.getStatusCode().value());

        JsonNode ageRuleSchema = objectMapper.readTree("""
            {"fields": [{"id": "memberSince", "type": "date", "visibleToRoles": ["VIP"]}]}
            """);
        JsonNode ageRules = objectMapper.readTree("""
            [{"targetFieldId": "waiver", "action": "SHOW", "conditions": [{"field": "memberSince", "operator": "ageAtEventDate", "value": 18}]}]
            """);
        ResponseStatusException ex2 = assertThrows(ResponseStatusException.class, () ->
                evaluator.validateRoleVisibilityGuardrails(ageRuleSchema, ageRules));
        assertEquals(400, ex2.getStatusCode().value());

        JsonNode dobCategorySchema = objectMapper.readTree("""
            {"fields": [{"id": "customBirthInput", "type": "text", "category": "DATE_OF_BIRTH", "visibleToRoles": ["VIP"]}]}
            """);
        ResponseStatusException ex3 = assertThrows(ResponseStatusException.class, () ->
                evaluator.validateRoleVisibilityGuardrails(dobCategorySchema, null));
        assertEquals(400, ex3.getStatusCode().value());
    }
}
