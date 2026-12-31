package com.kahua.assets.controller;

import com.kahua.assets.dto.*;
import com.kahua.assets.entity.Person;
import com.kahua.assets.service.GateAssignmentService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/gate-assignments")
@RequiredArgsConstructor
@RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.VIEWER)
public class GateAssignmentController {

    private final GateAssignmentService gateAssignmentService;

    // 1. Requirements / Quotas
    @GetMapping("/requirements")
    public ResponseEntity<List<ShiftGateRequirementDto>> getRequirements(@RequestParam UUID shiftId) {
        return ResponseEntity.ok(gateAssignmentService.getRequirements(shiftId));
    }

    @PutMapping("/requirements")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<List<ShiftGateRequirementDto>> updateRequirements(
            @RequestParam UUID shiftId,
            @Valid @RequestBody List<ShiftGateRequirementDto> dtos) {
        return ResponseEntity.ok(gateAssignmentService.updateRequirements(shiftId, dtos));
    }

    @PostMapping("/requirements/template")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<List<ShiftGateRequirementDto>> applyTemplate(
            @RequestParam UUID shiftId,
            @RequestParam(defaultValue = "BUSY") String template) {
        return ResponseEntity.ok(gateAssignmentService.applyTemplate(shiftId, template));
    }

    @GetMapping("/presets")
    public ResponseEntity<List<GatePresetQuotaDto>> getPresetQuotas(
            @RequestParam(defaultValue = "BUSY") String presetType) {
        return ResponseEntity.ok(gateAssignmentService.getPresetQuotas(presetType));
    }

    @PutMapping("/presets")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<List<GatePresetQuotaDto>> updatePresetQuotas(
            @RequestParam(defaultValue = "BUSY") String presetType,
            @Valid @RequestBody List<GatePresetQuotaDto> dtos) {
        return ResponseEntity.ok(gateAssignmentService.updatePresetQuotas(presetType, dtos));
    }

    // 2. Workers Management
    @GetMapping("/workers")
    public ResponseEntity<List<Person>> getWorkers(@RequestParam UUID shiftId) {
        return ResponseEntity.ok(gateAssignmentService.getWorkers(shiftId));
    }

    @PostMapping(value = "/workers/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<List<PersonBulkWorkerDto>> parseWorkersFile(@RequestParam("file") MultipartFile file) {
        return ResponseEntity.ok(gateAssignmentService.parseWorkersFile(file));
    }

    @PostMapping("/workers/bulk")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<List<Person>> bulkUploadWorkers(
            @RequestParam UUID shiftId,
            @Valid @RequestBody List<PersonBulkWorkerDto> dtos) {
        return ResponseEntity.ok(gateAssignmentService.bulkUploadWorkers(shiftId, dtos));
    }

    @PatchMapping("/workers/{personId}")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<Person> patchWorker(
            @PathVariable UUID personId,
            @Valid @RequestBody PersonPatchDto patchDto) {
        return ResponseEntity.ok(gateAssignmentService.patchWorker(personId, patchDto));
    }

    // 3. Smart Gate Assignment
    @PostMapping("/assign")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<List<Person>> assignGates(@RequestParam UUID shiftId) {
        return ResponseEntity.ok(gateAssignmentService.assignGates(shiftId));
    }

    // 4. Summary & Status
    @GetMapping("/summary")
    public ResponseEntity<GateAssignmentSummaryDto> getSummary(@RequestParam UUID shiftId) {
        return ResponseEntity.ok(gateAssignmentService.getSummary(shiftId));
    }

    // 5. Org Gate Preferences
    @GetMapping("/preferences")
    public ResponseEntity<List<OrgGatePreferenceDto>> getPreferences(@RequestParam UUID shiftId) {
        return ResponseEntity.ok(gateAssignmentService.getPreferences(shiftId));
    }

    @PutMapping("/preferences")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<List<OrgGatePreferenceDto>> updatePreferences(
            @RequestParam UUID shiftId,
            @Valid @RequestBody List<OrgGatePreferenceDto> dtos) {
        return ResponseEntity.ok(gateAssignmentService.updatePreferences(shiftId, dtos));
    }

    // 6. Excel Streaming Export
    @GetMapping("/export")
    public ResponseEntity<byte[]> exportAssignments(@RequestParam UUID shiftId) {
        byte[] excelBytes = gateAssignmentService.exportAssignmentsExcel(shiftId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"gate_assignments_" + shiftId + ".xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(excelBytes);
    }

    // 7. Seller Sticker Management (Unidirectional)
    @PostMapping("/stickers")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<PersonStickerDto> createOrGetSticker(@Valid @RequestBody PersonStickerDto dto) {
        return ResponseEntity.ok(gateAssignmentService.createOrGetSellerSticker(
                dto.getShiftId(),
                dto.getPersonId(),
                dto.getGateId()
        ));
    }

    @GetMapping("/stickers")
    public ResponseEntity<List<PersonStickerDto>> getSessionStickers(@RequestParam UUID shiftId) {
        return ResponseEntity.ok(gateAssignmentService.getSessionStickers(shiftId));
    }

    @PostMapping("/stickers/bulk")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.MANAGER)
    public ResponseEntity<List<PersonStickerDto>> generateMissingStickers(@RequestParam UUID shiftId) {
        return ResponseEntity.ok(gateAssignmentService.generateMissingSellerStickers(shiftId));
    }
}
