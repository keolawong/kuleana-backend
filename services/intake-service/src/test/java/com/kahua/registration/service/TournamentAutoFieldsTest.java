package com.kahua.registration.service;

import com.kahua.registration.entity.FormMode;
import com.kahua.registration.entity.RegistrationForm;
import com.kahua.registration.entity.RegistrationOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TournamentAutoFieldsTest {

    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().findAndAddModules().build();
    }

    @Test
    void withTournamentAutoFieldsInjectsWeightAndHeightFromConfigJsonWithoutOptionMetadata() throws Exception {
        RegistrationForm form = RegistrationForm.builder()
                .formMode(FormMode.COMPETITION_CATEGORIES)
                .build();
        JsonNode schemaJson = objectMapper.readTree("{\"fields\": []}");
        JsonNode configJson = objectMapper.readTree("{\"requireWeight\": true, \"requireHeight\": true}");

        JsonNode result = RegistrationFormService.withTournamentAutoFields(
                form, List.of(), schemaJson, configJson, objectMapper);

        JsonNode fields = result.get("fields");
        assertNotNull(fields);
        assertEquals(2, fields.size());

        JsonNode weightField = fields.get(0);
        assertEquals("weight", weightField.get("id").asText());
        assertEquals("weight", weightField.get("systemKey").asText());
        assertEquals("number", weightField.get("type").asText());
        assertEquals("Weight", weightField.get("label").asText());
        assertTrue(weightField.get("required").asBoolean());

        JsonNode heightField = fields.get(1);
        assertEquals("height", heightField.get("id").asText());
        assertEquals("height", heightField.get("systemKey").asText());
        assertEquals("text", heightField.get("type").asText());
        assertEquals("Height", heightField.get("label").asText());
        assertTrue(heightField.get("required").asBoolean());
    }

    @Test
    void resolveAutoCriteriaRespectsConfigJsonFlagsAndOptionMetadata() throws Exception {
        JsonNode configWeightOnly = objectMapper.readTree("{\"requireWeight\": true, \"requireHeight\": false}");
        RegistrationFormService.DivisionAutoCriteria c1 =
                RegistrationFormService.resolveAutoCriteria(List.of(), configWeightOnly);
        assertTrue(c1.usesWeight());
        assertFalse(c1.usesHeight());

        RegistrationOption optWithHeight = RegistrationOption.builder()
                .metadataJson(objectMapper.readTree("{\"height\": \"160cm\"}"))
                .build();
        RegistrationFormService.DivisionAutoCriteria c2 =
                RegistrationFormService.resolveAutoCriteria(List.of(optWithHeight), configWeightOnly);
        assertTrue(c2.usesWeight());
        assertTrue(c2.usesHeight());
    }

    @Test
    void validateTournamentWeightAndHeightAnswersEnforcesConfigJsonFlags() throws Exception {
        RegistrationForm form = RegistrationForm.builder()
                .formMode(FormMode.COMPETITION_CATEGORIES)
                .build();
        JsonNode configJson = objectMapper.readTree("{\"requireWeight\": true, \"requireHeight\": true}");

        // Missing weight -> throws
        JsonNode missingWeight = objectMapper.readTree("{\"height\": \"5'10\\\"\"}");
        IllegalArgumentException exMissingWeight = assertThrows(IllegalArgumentException.class, () ->
                RegistrationSubmissionService.validateTournamentWeightAndHeightAnswers(
                        form, List.of(), configJson, missingWeight));
        assertTrue(exMissingWeight.getMessage().contains("Weight is required"));

        // Non-numeric weight -> throws
        JsonNode invalidWeight = objectMapper.readTree("{\"weight\": \"abc\", \"height\": \"5'10\\\"\"}");
        IllegalArgumentException exInvalidWeight = assertThrows(IllegalArgumentException.class, () ->
                RegistrationSubmissionService.validateTournamentWeightAndHeightAnswers(
                        form, List.of(), configJson, invalidWeight));
        assertTrue(exInvalidWeight.getMessage().contains("Weight must be a valid number"));

        // Missing height -> throws
        JsonNode missingHeight = objectMapper.readTree("{\"weight\": \"68.5\"}");
        IllegalArgumentException exMissingHeight = assertThrows(IllegalArgumentException.class, () ->
                RegistrationSubmissionService.validateTournamentWeightAndHeightAnswers(
                        form, List.of(), configJson, missingHeight));
        assertTrue(exMissingHeight.getMessage().contains("Height is required"));

        // Both present and valid -> passes
        JsonNode validAnswers = objectMapper.readTree("{\"weight\": \"68.5\", \"height\": \"175 cm\"}");
        assertDoesNotThrow(() ->
                RegistrationSubmissionService.validateTournamentWeightAndHeightAnswers(
                        form, List.of(), configJson, validAnswers));
    }
}
