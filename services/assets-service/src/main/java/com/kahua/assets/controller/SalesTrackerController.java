package com.kahua.assets.controller;

import com.kahua.assets.dto.ShiftSalesDto;
import com.kahua.assets.dto.ShiftWorkerDto;
import com.kahua.assets.service.SalesTrackerService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/sales-tracker")
@RequiredArgsConstructor
@RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.VIEWER)
public class SalesTrackerController {

    private final SalesTrackerService salesTrackerService;

    @GetMapping("/{shiftId}/snapshots")
    public ResponseEntity<List<ShiftSalesDto>> getSnapshots(@PathVariable UUID shiftId) {
        return ResponseEntity.ok(salesTrackerService.getShiftSales(shiftId));
    }

    @PostMapping("/{shiftId}/snapshots")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<ShiftSalesDto> recordSnapshot(
            @PathVariable UUID shiftId,
            @Valid @RequestBody ShiftSalesDto dto) {
        ShiftSalesDto saved = salesTrackerService.saveShiftSales(shiftId, dto);
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @GetMapping("/{shiftId}/roles")
    public ResponseEntity<List<ShiftWorkerDto>> getRoles(@PathVariable UUID shiftId) {
        return ResponseEntity.ok(salesTrackerService.getShiftWorkers(shiftId));
    }

    @PutMapping("/{shiftId}/roles")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<List<ShiftWorkerDto>> updateRoles(
            @PathVariable UUID shiftId,
            @Valid @RequestBody List<ShiftWorkerDto> dtos) {
        return ResponseEntity.ok(salesTrackerService.updateShiftWorkers(shiftId, dtos));
    }

    @DeleteMapping("/{shiftId}/reset")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<Void> resetShiftSales(@PathVariable UUID shiftId) {
        salesTrackerService.resetShiftSales(shiftId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{shiftId}/windows")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<Void> removeWindowSales(
            @PathVariable UUID shiftId,
            @RequestParam String windowName) {
        salesTrackerService.removeWindowSales(shiftId, windowName);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{shiftId}/gates")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<Void> removeGateSales(
            @PathVariable UUID shiftId,
            @RequestParam String gateName) {
        salesTrackerService.removeGateSales(shiftId, gateName);
        return ResponseEntity.noContent().build();
    }
}
