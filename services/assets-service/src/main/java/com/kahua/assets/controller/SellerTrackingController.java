package com.kahua.assets.controller;

import com.kahua.assets.dto.SellerPerformanceDto;
import com.kahua.assets.service.SellerTrackingService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping({"/api/seller-tracking", "/seller-tracking"})
@RequiredArgsConstructor
@RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.VIEWER)
public class SellerTrackingController {

    private final SellerTrackingService sellerTrackingService;

    @GetMapping("/performance")
    public ResponseEntity<List<SellerPerformanceDto>> getSellerPerformance(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader,
            @RequestParam(required = false) UUID operationId,
            @RequestParam(required = false) UUID shiftId,
            @RequestParam(required = false) UUID gateId,
            @RequestParam(required = false) String search,
            @RequestParam(required = false, defaultValue = "true") Boolean activeOperationsOnly) {

        List<SellerPerformanceDto> performance = sellerTrackingService.getSellerPerformance(operationId, shiftId, gateId, search, activeOperationsOnly, orgIdHeader);
        return ResponseEntity.ok(performance);
    }
}
