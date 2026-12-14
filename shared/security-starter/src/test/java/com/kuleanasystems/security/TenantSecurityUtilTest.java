package com.kuleanasystems.security;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantSecurityUtilTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private Authentication authWith(String... authorities) {
        return new UsernamePasswordAuthenticationToken(
                "user",
                null,
                List.of(authorities).stream().map(SimpleGrantedAuthority::new).toList()
        );
    }

    @Test
    void resolvesMemberOrgAndBlocksNonMemberOrg() {
        Authentication auth = authWith("ROLE_USER", "ORG_" + ORG_A);

        assertThat(TenantSecurityUtil.resolveEffectiveOrgId(ORG_A.toString(), auth)).isEqualTo(ORG_A);
        assertThat(TenantSecurityUtil.resolveEffectiveOrgId(null, auth)).isEqualTo(ORG_A);

        assertThatThrownBy(() -> TenantSecurityUtil.resolveEffectiveOrgId(ORG_B.toString(), auth))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        assertThatThrownBy(() -> TenantSecurityUtil.resolveEffectiveOrgId("all", auth))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void superAdminCanQueryAllOrSpecificOrg() {
        Authentication superAdmin = authWith("ROLE_SUPERADMIN");

        assertThat(TenantSecurityUtil.resolveEffectiveOrgId("all", superAdmin)).isNull();
        assertThat(TenantSecurityUtil.resolveEffectiveOrgId(ORG_B.toString(), superAdmin)).isEqualTo(ORG_B);
    }

    @Test
    void invalidUuidThrowsBadRequest() {
        Authentication auth = authWith("ROLE_USER", "ORG_" + ORG_A);

        assertThatThrownBy(() -> TenantSecurityUtil.resolveEffectiveOrgId("not-a-uuid", auth))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
