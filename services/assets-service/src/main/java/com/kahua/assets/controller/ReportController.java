package com.kahua.assets.controller;

import com.kahua.assets.dto.report.OperationReportDto;
import com.kahua.assets.dto.report.ShiftReportDto;
import com.kahua.assets.service.ReportService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/api/reports", "/reports"})
@RequiredArgsConstructor
@RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.VIEWER)
public class ReportController {

    private final ReportService reportService;

    @GetMapping("/shifts/{shiftId}")
    public ResponseEntity<ShiftReportDto> getShiftReport(@PathVariable UUID shiftId) {
        return ResponseEntity.ok(reportService.getShiftReport(shiftId));
    }

    @GetMapping("/operations/{operationId}")
    public ResponseEntity<OperationReportDto> getOperationReport(@PathVariable UUID operationId) {
        return ResponseEntity.ok(reportService.getOperationReport(operationId));
    }
}
