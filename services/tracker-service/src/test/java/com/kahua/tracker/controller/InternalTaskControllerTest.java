package com.kahua.tracker.controller;

import com.kahua.tracker.service.v2.BatchIngestService;
import com.kuleanasystems.security.InternalServiceAuthFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class InternalTaskControllerTest {

    private MockMvc mockMvc;

    @Mock
    private BatchIngestService batchIngestService;

    @InjectMocks
    private InternalTaskController internalTaskController;

    private static final String TEST_API_KEY = "test-secret-key-1234";

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(internalTaskController).build();
        ReflectionTestUtils.setField(internalTaskController, "internalServiceKey", TEST_API_KEY);
    }

    @Test
    void processBatch_shouldReturn401_whenServiceKeyIsMissingOrInvalid() throws Exception {
        UUID batchId = UUID.randomUUID();

        mockMvc.perform(post("/api/internal/tasks/process-batch/{batchId}", batchId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/internal/tasks/process-batch/{batchId}", batchId)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "invalid-key"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(batchIngestService);
    }

    @Test
    void processBatch_shouldInvokeBatchIngestService_andReturn200() throws Exception {
        UUID batchId = UUID.randomUUID();
        when(batchIngestService.processBatch(eq(batchId), eq("cloud-task-worker"))).thenReturn(5);

        mockMvc.perform(post("/api/internal/tasks/process-batch/{batchId}", batchId)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, TEST_API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batchId").value(batchId.toString()))
                .andExpect(jsonPath("$.processed").value(5));

        verify(batchIngestService).processBatch(eq(batchId), eq("cloud-task-worker"));
    }
}
