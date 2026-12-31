package com.kahua.tracker.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.BulkIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestAcceptedResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestEventItem;
import com.kahua.tracker.service.v2.BatchIngestService;
import com.kuleanasystems.security.InternalServiceAuthFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class InternalIngestControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private BatchIngestService batchIngestService;

    @InjectMocks
    private InternalIngestController controller;

    private static final String TEST_API_KEY = "test-internal-service-key";

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        ReflectionTestUtils.setField(controller, "internalServiceKey", TEST_API_KEY);
    }

    @Test
    void endpoints_return401_whenServiceKeyMissingOrInvalid() throws Exception {
        UUID orgId = UUID.randomUUID();
        IngestEventItem item = new IngestEventItem(
                "auth:user:1:INIT", "USER_LIFECYCLE", "1",
                null, null, "CREATED", "CREATE", null, null, null, null, null, null, null);
        String body = objectMapper.writeValueAsString(item);

        mockMvc.perform(post("/api/internal/ingest/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Org-Id", orgId.toString())
                        .content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/internal/ingest/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, "wrong-key")
                        .header("X-Org-Id", orgId.toString())
                        .content(body))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(batchIngestService);
    }

    @Test
    void endpoints_return400_whenOrgIdMissingOrInvalid() throws Exception {
        IngestEventItem item = new IngestEventItem(
                "auth:user:1:INIT", "USER_LIFECYCLE", "1",
                null, null, "CREATED", "CREATE", null, null, null, null, null, null, null);
        String body = objectMapper.writeValueAsString(item);

        mockMvc.perform(post("/api/internal/ingest/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, TEST_API_KEY)
                        .content(body))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/internal/ingest/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, TEST_API_KEY)
                        .header("X-Org-Id", "not-a-uuid")
                        .content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(batchIngestService);
    }

    @Test
    void ingestSingleAndBulkAndAudit_return202WithValidHeaders() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID batchId = UUID.randomUUID();
        UUID auditId = UUID.randomUUID();

        IngestEventItem item = new IngestEventItem(
                "auth:user:u1:INIT", "USER_LIFECYCLE", "u1",
                null, null, "CREATED", "CREATE", null, null, null, null, null, null, null);
        BulkIngestRequest bulk = new BulkIngestRequest(List.of(item));
        AuditIngestRequest audit = new AuditIngestRequest(
                "auth:audit:group:g1:GROUP_CREATED:e1", "GROUP_CREATED", "AUTH_GROUP", "g1",
                "admin-1", "USER", List.of("ORG_ADMIN"),
                null, null, null, null, null, null, "GROUP_ADMIN", null, "ALLOWED", null, null);

        when(batchIngestService.ingestBatch(eq(orgId), eq("internal-service"), any()))
                .thenReturn(new IngestAcceptedResponse(batchId, 1, "ACCEPTED"));
        when(batchIngestService.ingestAudit(eq(orgId), eq("internal-service"), eq("SERVICE"), eq(List.of("SERVICE")), any()))
                .thenReturn(new AuditIngestResponse(auditId, orgId, "GROUP_CREATED", "AUTH_GROUP", "g1", "ALLOWED", OffsetDateTime.now()));

        mockMvc.perform(post("/api/internal/ingest/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, TEST_API_KEY)
                        .header("X-Org-Id", orgId.toString())
                        .content(objectMapper.writeValueAsString(item)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.batchId").value(batchId.toString()))
                .andExpect(jsonPath("$.acceptedCount").value(1));

        mockMvc.perform(post("/api/internal/ingest/events/bulk")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, TEST_API_KEY)
                        .header("X-Org-Id", orgId.toString())
                        .content(objectMapper.writeValueAsString(bulk)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.batchId").value(batchId.toString()));

        mockMvc.perform(post("/api/internal/ingest/audit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(InternalServiceAuthFilter.HEADER_INTERNAL_KEY, TEST_API_KEY)
                        .header("X-Org-Id", orgId.toString())
                        .content(objectMapper.writeValueAsString(audit)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(auditId.toString()))
                .andExpect(jsonPath("$.action").value("GROUP_CREATED"));
    }
}
