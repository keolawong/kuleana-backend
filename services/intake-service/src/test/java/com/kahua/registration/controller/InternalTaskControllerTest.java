package com.kahua.registration.controller;

import com.kahua.registration.service.RegistrationOutboxService;
import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
class InternalTaskControllerTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private RegistrationOutboxService outboxService;

    private MockMvc mockMvc;

    private static final String VALID_KEY = "test-internal-key";

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    @Test
    void rejectsMissingInternalTaskKey() throws Exception {
        UUID outboxId = UUID.randomUUID();

        mockMvc.perform(post("/api/internal/tasks/process-outbox/{id}", outboxId))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(outboxService);
    }

    @Test
    void rejectsInvalidInternalTaskKey() throws Exception {
        UUID outboxId = UUID.randomUUID();

        mockMvc.perform(post("/api/internal/tasks/process-outbox/{id}", outboxId)
                        .header("X-Internal-Task-Key", "wrong-key"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(outboxService);
    }

    @Test
    void returnsOkWhenOutboxProcessingSucceeds() throws Exception {
        UUID outboxId = UUID.randomUUID();
        when(outboxService.processOutboxRecord(outboxId, 2)).thenReturn(true);

        mockMvc.perform(post("/api/internal/tasks/process-outbox/{id}", outboxId)
                        .header("X-Internal-Task-Key", VALID_KEY)
                        .header("X-CloudTasks-TaskRetryCount", "2"))
                .andExpect(status().isOk());

        verify(outboxService).processOutboxRecord(outboxId, 2);
    }

    @Test
    void mapsPermanentIllegalArgumentErrorTo400() throws Exception {
        UUID outboxId = UUID.randomUUID();
        when(outboxService.processOutboxRecord(outboxId, 0))
                .thenThrow(new IllegalArgumentException("Outbox record not found: " + outboxId));

        mockMvc.perform(post("/api/internal/tasks/process-outbox/{id}", outboxId)
                        .header("X-Internal-Task-Key", VALID_KEY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void mapsDownstreamClient4xxErrorTo400() throws Exception {
        UUID outboxId = UUID.randomUUID();
        when(outboxService.processOutboxRecord(outboxId, 0))
                .thenThrow(new HttpClientErrorException(HttpStatus.UNPROCESSABLE_ENTITY));

        mockMvc.perform(post("/api/internal/tasks/process-outbox/{id}", outboxId)
                        .header("X-Internal-Task-Key", VALID_KEY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void mapsMissingEntityTo404() throws Exception {
        UUID outboxId = UUID.randomUUID();
        when(outboxService.processOutboxRecord(outboxId, 0))
                .thenThrow(new EntityNotFoundException("Missing entity"));

        mockMvc.perform(post("/api/internal/tasks/process-outbox/{id}", outboxId)
                        .header("X-Internal-Task-Key", VALID_KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void mapsTransientFailureTo500ForCloudTasksRetry() throws Exception {
        UUID outboxId = UUID.randomUUID();
        when(outboxService.processOutboxRecord(outboxId, 1))
                .thenThrow(new IllegalStateException("Outbox processing failed on attempt 2"));

        mockMvc.perform(post("/api/internal/tasks/process-outbox/{id}", outboxId)
                        .header("X-Internal-Task-Key", VALID_KEY)
                        .header("X-CloudTasks-TaskRetryCount", "1"))
                .andExpect(status().isInternalServerError());
    }
}
