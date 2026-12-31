package com.kahua.assets.controller;

import com.kahua.assets.dto.ActiveCheckinSessionDto;
import com.kahua.assets.service.ActiveCheckinSessionService;
import com.kuleanasystems.security.annotation.RequiresAccess;
import com.kuleanasystems.security.model.AccessTier;
import com.kuleanasystems.security.model.SubApp;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/check-in/sessions", "/check-in/sessions"})
@RequiredArgsConstructor
@RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.VIEWER)
public class ActiveCheckinSessionController {

    private final ActiveCheckinSessionService activeCheckinSessionService;

    @PostMapping("/heartbeat")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<ActiveCheckinSessionDto> heartbeat(@Valid @RequestBody ActiveCheckinSessionDto dto) {
        return ResponseEntity.ok(activeCheckinSessionService.recordHeartbeat(dto));
    }

    @GetMapping("/active")
    public ResponseEntity<List<ActiveCheckinSessionDto>> getActiveSessions(
            @RequestHeader(value = "X-Org-Id", required = false) String orgIdHeader) {
        return ResponseEntity.ok(activeCheckinSessionService.getActiveSessions(orgIdHeader));
    }

    @PostMapping("/close")
    @RequiresAccess(app = SubApp.ASSETS, minTier = AccessTier.OPERATOR)
    public ResponseEntity<Void> closeSession(
            @RequestParam(required = false) String username,
            @RequestBody(required = false) Map<String, Object> body) {
        String targetUsername = username;
        if ((targetUsername == null || targetUsername.isBlank()) && body != null && body.get("username") != null) {
            targetUsername = body.get("username").toString();
        }
        if (targetUsername != null && !targetUsername.isBlank()) {
            activeCheckinSessionService.closeSession(targetUsername);
        }
        return ResponseEntity.noContent().build();
    }
}
