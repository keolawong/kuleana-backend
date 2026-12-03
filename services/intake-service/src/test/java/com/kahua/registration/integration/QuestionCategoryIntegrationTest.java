package com.kahua.registration.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.kahua.registration.entity.FormMode;
import com.kahua.registration.entity.RegistrationForm;
import com.kahua.registration.entity.RegistrationFormVersion;
import com.kahua.registration.repository.QuestionCategoryRepository;
import com.kahua.registration.repository.RegistrationFormRepository;
import com.kahua.registration.repository.RegistrationFormVersionRepository;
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
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class QuestionCategoryIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private QuestionCategoryRepository categoryRepository;

    @Autowired
    private RegistrationFormRepository formRepository;

    @Autowired
    private RegistrationFormVersionRepository formVersionRepository;

    private MockMvc mockMvc;
    private UUID orgId;
    private String adminToken;
    private String ownerToken;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();

        orgId = UUID.randomUUID();
        adminToken = buildJwt("admin@example.com", "ADMIN", orgId);
        ownerToken = buildJwt("owner@example.com", "OWNER", orgId);
    }

    @Test
    void autoSeedsDefaultsAndSupportsCrudAndArchiveWhenReferenced() throws Exception {
        // 1. First GET auto-seeds 12 standard categories; OWNER can read
        MvcResult listRes = mockMvc.perform(get("/api/registration/admin/question-categories")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(12)))
                .andExpect(jsonPath("$[0].code").value("FIRST_NAME"))
                .andExpect(jsonPath("$[4].code").value("DATE_OF_BIRTH"))
                .andExpect(jsonPath("$[11].code").value("EMERGENCY_CONTACT_PHONE"))
                .andReturn();

        JsonNode seeded = objectMapper.readTree(listRes.getResponse().getContentAsString());
        assertTrue(seeded.get(0).get("sortOrder").asInt() < seeded.get(1).get("sortOrder").asInt());

        // 2. OWNER cannot create/update/delete
        mockMvc.perform(post("/api/registration/admin/question-categories")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("label", "Shirt Size"))))
                .andExpect(status().isForbidden());

        // 3. Create category with auto-generated code from label
        MvcResult createRes = mockMvc.perform(post("/api/registration/admin/question-categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "label", "T-Shirt Size",
                                "description", "Unisex size",
                                "sortOrder", 130))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("T_SHIRT_SIZE"))
                .andExpect(jsonPath("$.label").value("T-Shirt Size"))
                .andExpect(jsonPath("$.isActive").value(true))
                .andReturn();

        UUID categoryId = UUID.fromString(
                objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText());

        // 4. Duplicate code returns 409 Conflict
        mockMvc.perform(post("/api/registration/admin/question-categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "code", "t-shirt size",
                                "label", "Duplicate Shirt Size"))))
                .andExpect(status().isConflict());

        // 5. Update category
        mockMvc.perform(put("/api/registration/admin/question-categories/{categoryId}", categoryId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "label", "Apparel Size",
                                "sortOrder", 135))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.label").value("Apparel Size"))
                .andExpect(jsonPath("$.sortOrder").value(135));

        // 6. Reference category in a form version schema_json -> DELETE archives instead of deleting
        RegistrationForm form = formRepository.save(RegistrationForm.builder()
                .orgId(orgId)
                .slug("cat-test-form")
                .title("Category Test Form")
                .formMode(FormMode.GENERAL_EVENT)
                .build());

        formVersionRepository.save(RegistrationFormVersion.builder()
                .form(form)
                .version(1)
                .schemaJson(objectMapper.readTree("""
                    {"fields": [{"id": "shirt", "label": "Shirt", "type": "select", "category": "T_SHIRT_SIZE"}]}
                    """))
                .logicRulesJson(objectMapper.createArrayNode())
                .configJson(objectMapper.createObjectNode())
                .cutoffWindowsJson(objectMapper.createArrayNode())
                .build());

        mockMvc.perform(delete("/api/registration/admin/question-categories/{categoryId}", categoryId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isActive").value(false));

        // Excluded by default, included with includeArchived=true
        mockMvc.perform(get("/api/registration/admin/question-categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(12)));

        mockMvc.perform(get("/api/registration/admin/question-categories")
                        .param("includeArchived", "true")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(13)));

        // 7. Deleting an already-archived (or unreferenced) category hard-deletes it
        mockMvc.perform(delete("/api/registration/admin/question-categories/{categoryId}", categoryId)
                        .header("Authorization", "Bearer " + adminToken)
                        .header("X-Org-Id", orgId.toString()))
                .andExpect(status().isNoContent());

        assertFalse(categoryRepository.findById(categoryId).isPresent());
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
