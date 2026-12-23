package com.kuleanasystems.auth.controller;

import com.kuleanasystems.security.annotation.PublicEndpoint;
import com.kuleanasystems.security.jwt.RsaKeyProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Publishes the active RSA public key set for RS256 JWT verification across Kuleana sub-apps.
 */
@RestController
@RequiredArgsConstructor
public class JwksController {

    private final RsaKeyProvider rsaKeyProvider;

    @PublicEndpoint
    @GetMapping("/.well-known/jwks.json")
    public Map<String, Object> getJwkSet() {
        return rsaKeyProvider.getJwkSet();
    }
}
