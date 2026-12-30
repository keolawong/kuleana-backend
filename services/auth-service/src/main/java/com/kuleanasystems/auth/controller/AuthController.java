package com.kuleanasystems.auth.controller;

import com.kuleanasystems.auth.dto.AuthDtos;
import com.kuleanasystems.auth.service.AuthService;
import com.kuleanasystems.security.annotation.AuthenticatedEndpoint;
import com.kuleanasystems.security.annotation.PlatformScope;
import com.kuleanasystems.security.annotation.PublicEndpoint;
import com.kuleanasystems.security.context.OrgContextHolder;
import com.kuleanasystems.security.model.PlatformRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PublicEndpoint
    @GetMapping("/registration-config")
    public AuthDtos.RegistrationConfigResponse registrationConfig(
            @RequestParam(required = false, defaultValue = "admin") String app,
            @RequestParam(required = false) String org
    ) {
        return authService.getRegistrationConfig(app, org);
    }

    @PublicEndpoint
    @PostMapping("/register")
    public ResponseEntity<AuthDtos.RegisterResponse> register(
            @Valid @RequestBody AuthDtos.RegisterRequest request,
            HttpServletRequest httpReq
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request, httpReq));
    }

    @PublicEndpoint
    @PostMapping("/login")
    public AuthDtos.SessionResponse login(
            @Valid @RequestBody AuthDtos.LoginRequest request,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        return authService.login(request, httpReq, httpResp);
    }

    @PublicEndpoint
    @PostMapping("/refresh")
    public AuthDtos.SessionResponse refresh(HttpServletRequest httpReq, HttpServletResponse httpResp) {
        return authService.refresh(httpReq, httpResp);
    }

    @PublicEndpoint
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest httpReq, HttpServletResponse httpResp) {
        authService.logout(httpReq, httpResp);
        return ResponseEntity.noContent().build();
    }

    @AuthenticatedEndpoint
    @GetMapping("/me")
    public AuthDtos.SessionResponse me() {
        return authService.getMe(OrgContextHolder.require());
    }

    @AuthenticatedEndpoint
    @PostMapping("/switch-org")
    public AuthDtos.SessionResponse switchOrg(
            @Valid @RequestBody AuthDtos.SwitchOrgRequest request,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        return authService.switchOrg(OrgContextHolder.require(), request, httpReq, httpResp);
    }

    @PlatformScope(allowedRoles = {PlatformRole.KULE_SUPER_ADMIN})
    @PostMapping("/platform-mode")
    public AuthDtos.SessionResponse enterPlatformMode(HttpServletRequest httpReq, HttpServletResponse httpResp) {
        return authService.enterPlatformMode(OrgContextHolder.require(), httpReq, httpResp);
    }
}
