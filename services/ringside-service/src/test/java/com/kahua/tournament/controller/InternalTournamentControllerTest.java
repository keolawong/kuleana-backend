package com.kahua.tournament.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class InternalTournamentControllerTest {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mockMvc;

    private static final String VALID_KEY = "test-internal-key";

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    @Test
    void registrationWebhookRejectsInvalidApiKey() throws Exception {
        UUID tournamentId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        String body = """
            {
              "optionId": "%s",
              "submissionId": "%s",
              "changeType": "ADD"
            }
            """.formatted(UUID.randomUUID(), UUID.randomUUID());

        mockMvc.perform(post("/api/internal/tournaments/{id}/registration-webhook", tournamentId)
                        .header("X-Internal-Api-Key", "wrong-key")
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void registrationWebhookRejectsMissingApiKey() throws Exception {
        UUID tournamentId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        String body = """
            {
              "optionId": "%s",
              "submissionId": "%s",
              "changeType": "ADD"
            }
            """.formatted(UUID.randomUUID(), UUID.randomUUID());

        mockMvc.perform(post("/api/internal/tournaments/{id}/registration-webhook", tournamentId)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void registrationWebhookReturns400OnMissingRequiredFields() throws Exception {
        UUID tournamentId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();

        mockMvc.perform(post("/api/internal/tournaments/{id}/registration-webhook", tournamentId)
                        .header("X-Internal-Api-Key", VALID_KEY)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registrationWebhookReturns400OnInvalidChangeType() throws Exception {
        UUID tournamentId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        String body = """
            {
              "optionId": "%s",
              "submissionId": "%s",
              "changeType": "DROP_TABLE_INJECTION"
            }
            """.formatted(UUID.randomUUID(), UUID.randomUUID());

        mockMvc.perform(post("/api/internal/tournaments/{id}/registration-webhook", tournamentId)
                        .header("X-Internal-Api-Key", VALID_KEY)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registrationWebhookAcceptsValidPayload() throws Exception {
        UUID tournamentId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        String body = """
            {
              "optionId": "%s",
              "submissionId": "%s",
              "changeType": "LATE_REGISTRATION",
              "payload": {"competitor": "Kai Tanaka"}
            }
            """.formatted(UUID.randomUUID(), UUID.randomUUID());

        mockMvc.perform(post("/api/internal/tournaments/{id}/registration-webhook", tournamentId)
                        .header("X-Internal-Api-Key", VALID_KEY)
                        .header("X-Org-Id", orgId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recorded").value(0));
    }

    @Test
    void intakeSyncRejectsInvalidApiKey() throws Exception {
        mockMvc.perform(post("/api/internal/tournaments/intake-sync")
                        .header("X-Internal-Task-Key", "wrong-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"waiverVerified\":false}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void intakeSyncRejectsMissingApiKey() throws Exception {
        mockMvc.perform(post("/api/internal/tournaments/intake-sync")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"waiverVerified\":false}"))
                .andExpect(status().isUnauthorized());
    }
}
