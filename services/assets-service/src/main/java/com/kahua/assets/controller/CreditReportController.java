package com.kahua.assets.controller;

import com.kahua.assets.dto.CreditReportDto;
import com.kahua.assets.dto.CreditReportPatchDto;
import com.kahua.assets.entity.CreditReport;
import com.kahua.assets.service.CreditReportService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/credit-reports")
@RequiredArgsConstructor
@RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.VIEWER)
public class CreditReportController {

    private final CreditReportService creditReportService;

    @PostMapping
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<CreditReport> createCreditReport(@Valid @RequestBody CreditReportDto creditReportDto) {
        CreditReport createdCreditReport = creditReportService.createCreditReport(creditReportDto);
        return ResponseEntity.created(URI.create("/api/credit-reports/" + createdCreditReport.getCreditReportId())).body(createdCreditReport);
    }

    @PatchMapping("/{creditReportId}")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<CreditReport> updateCreditReport(@PathVariable UUID creditReportId, @RequestBody CreditReportPatchDto creditReportPatchDto) {
        CreditReport updatedCreditReport = creditReportService.updateCreditReport(creditReportId, creditReportPatchDto);
        return ResponseEntity.ok(updatedCreditReport);
    }

    @GetMapping
    public ResponseEntity<List<CreditReport>> getCreditReports(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) UUID orgId,
            @RequestParam(required = false) UUID creditReportId,
            @RequestParam(required = false) BigDecimal totalAmount,
            @RequestParam(required = false) UUID operationId,
            @RequestParam(required = false) UUID shiftId,
            @RequestParam(required = false) UUID gateId,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) UUID processId,
            @RequestParam(required = false) UUID personStickerId,
            @RequestParam(required = false) String createdBy,
            @RequestParam(required = false) Instant createdAt,
            @RequestParam(required = false) String updatedBy,
            @RequestParam(required = false) Instant updatedAt) {

        UUID effectiveOrgId = com.kahua.assets.security.AssetTenantUtil.resolveEffectiveOrgId(orgIdHeader, orgId);

        List<CreditReport> creditReports = creditReportService.searchCreditReports(
                creditReportId, totalAmount, operationId, effectiveOrgId, shiftId, gateId,
                deviceId, processId, personStickerId, createdBy, createdAt, updatedBy, updatedAt);

        if (creditReports.isEmpty()) {
            return ResponseEntity.noContent().build();
        }

        return ResponseEntity.ok(creditReports);
    }
}