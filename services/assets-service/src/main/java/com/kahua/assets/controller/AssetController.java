package com.kahua.assets.controller;

import com.kahua.assets.dto.AssetSearchResponseDto;
import com.kahua.assets.entity.Operation;
import com.kahua.assets.service.AssetService;
import com.kahua.assets.service.OperationService;
import com.kahua.assets.security.AssetTenantUtil;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
@RequestMapping("/api/assets")
@RequiredArgsConstructor
@RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.VIEWER)
public class AssetController {

    private final AssetService assetService;
    private final OperationService operationService;

    @GetMapping("/{operationId}")
    public ResponseEntity<AssetSearchResponseDto> searchAssets(
            @PathVariable UUID operationId,
            @RequestParam(required = false) String search) {
        Operation op = operationService.getOperationById(operationId);
        if (op != null && op.getOrgId() != null && !AssetTenantUtil.isMemberOf(op.getOrgId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to operation's assets");
        }

        UUID orgId = op != null ? op.getOrgId() : null;
        AssetSearchResponseDto assets = assetService.searchAssets(operationId, search, orgId);

        if ((assets.getCashBank() == null || assets.getCashBank().isEmpty()) &&
            (assets.getTicketBook() == null || assets.getTicketBook().isEmpty()) &&
            (assets.getDevice() == null || assets.getDevice().isEmpty())) {
            return ResponseEntity.noContent().build();
        }

        return ResponseEntity.ok(assets);
    }
}
