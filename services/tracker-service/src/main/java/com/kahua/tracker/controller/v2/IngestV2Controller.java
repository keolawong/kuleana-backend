package com.kahua.tracker.controller.v2;

import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.AuditIngestResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.BulkIngestRequest;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestAcceptedResponse;
import com.kahua.tracker.dto.v2.AuditAndControlDtos.IngestEventItem;
import com.kahua.tracker.security.TrackerAccessService;
import com.kahua.tracker.security.TrackerPermission;
import com.kahua.tracker.service.v2.BatchIngestService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v2/ingest")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class IngestV2Controller {

    private final BatchIngestService batchIngestService;
    private final TrackerAccessService accessService;

    @PostMapping("/events")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.OPERATOR)
    public ResponseEntity<IngestAcceptedResponse> ingestSingle(
            @Valid @RequestBody IngestEventItem event,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.INGEST_WRITE);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.accepted().body(
                batchIngestService.ingestBatch(orgId, accessService.getActorId(auth), List.of(event)));
    }

    @PostMapping("/events/bulk")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.OPERATOR)
    public ResponseEntity<IngestAcceptedResponse> ingestBulk(
            @Valid @RequestBody BulkIngestRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.INGEST_WRITE);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.accepted().body(
                batchIngestService.ingestBatch(orgId, accessService.getActorId(auth), request.events()));
    }

    @PostMapping("/audit")
    @RequiresAccess(app = SubApp.TRACKER, minTier = AccessTier.OPERATOR)
    public ResponseEntity<AuditIngestResponse> ingestAudit(
            @Valid @RequestBody AuditIngestRequest request,
            Authentication auth
    ) {
        accessService.requirePermission(auth, TrackerPermission.INGEST_WRITE);
        UUID orgId = accessService.requireOrgId();
        return ResponseEntity.accepted().body(
                batchIngestService.ingestAudit(orgId, accessService.getActorId(auth), "USER", List.of(), request));
    }
}
