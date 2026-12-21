package com.kahua.assets.security;

import com.kahua.assets.entity.CashBank;
import com.kahua.assets.entity.Gate;
import com.kahua.assets.entity.Operation;
import com.kahua.assets.entity.Person;
import com.kahua.assets.entity.Shift;
import com.kahua.assets.entity.TicketBook;
import com.kuleanasystems.security.TenantSecurityUtil;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/**
 * Helper for enforcing multi-tenant organization ownership across assets-service controllers and services.
 */
public final class AssetTenantUtil {

    private AssetTenantUtil() {}

    public static Authentication requireAuthentication() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Authentication required");
        }
        return auth;
    }

    public static UUID resolveEffectiveOrgId(String orgIdHeader, UUID orgIdParam) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String targetOrgStr = (orgIdParam != null) ? orgIdParam.toString() : orgIdHeader;
        return TenantSecurityUtil.resolveEffectiveOrgId(targetOrgStr, auth);
    }

    public static UUID resolveEffectiveOrgId(String orgIdHeader) {
        return resolveEffectiveOrgId(orgIdHeader, null);
    }

    public static void requireOrgAccess(UUID orgId) {
        Authentication auth = requireAuthentication();
        if (orgId != null && !TenantSecurityUtil.isMemberOf(auth, orgId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to organization: " + orgId);
        }
    }

    public static void requireOperationAccess(Operation operation) {
        requireOrgAccess(operation != null ? operation.getOrgId() : null);
    }

    public static void requireShiftAccess(Shift shift) {
        UUID orgId = (shift != null && shift.getOperation() != null) ? shift.getOperation().getOrgId() : null;
        requireOrgAccess(orgId);
    }

    public static void requireGateAccess(Gate gate) {
        UUID orgId = (gate != null && gate.getOperation() != null) ? gate.getOperation().getOrgId() : null;
        requireOrgAccess(orgId);
    }

    public static void requirePersonAccess(Person person) {
        requireOrgAccess(person != null ? person.getOrgId() : null);
    }

    public static void requireCashBankAccess(CashBank cashBank) {
        if (cashBank == null) {
            requireAuthentication();
            return;
        }
        UUID orgId = resolveOrgId(cashBank.getOperation(), cashBank.getShift(), cashBank.getGate());
        requireOrgAccess(orgId);
    }

    public static void requireTicketBookAccess(TicketBook ticketBook) {
        if (ticketBook == null) {
            requireAuthentication();
            return;
        }
        UUID orgId = resolveOrgId(ticketBook.getOperation(), ticketBook.getShift(), ticketBook.getGate());
        requireOrgAccess(orgId);
    }

    public static UUID resolveOrgId(Operation operation, Shift shift, Gate gate) {
        if (operation != null && operation.getOrgId() != null) {
            return operation.getOrgId();
        }
        if (shift != null && shift.getOperation() != null && shift.getOperation().getOrgId() != null) {
            return shift.getOperation().getOrgId();
        }
        if (gate != null && gate.getOperation() != null && gate.getOperation().getOrgId() != null) {
            return gate.getOperation().getOrgId();
        }
        return null;
    }

    public static String resolveCurrentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getName() != null
                && !auth.getName().isBlank() && !"anonymousUser".equals(auth.getName())) {
            return auth.getName();
        }
        return "System";
    }
}
