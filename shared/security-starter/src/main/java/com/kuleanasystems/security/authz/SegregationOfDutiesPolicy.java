package com.kuleanasystems.security.authz;

import com.kuleanasystems.security.model.AccessTier;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;

/**
 * Enforces Segregation of Duties (SoD) rules across Kuleana access tiers.
 *
 * <p>Core rule: {@link AccessTier#AUDITOR} is strictly read-only and MUST NOT be held
 * simultaneously with {@link AccessTier#OPERATOR}, {@link AccessTier#MANAGER},
 * or {@link AccessTier#APPROVER} in the same organization/sub-app scope.</p>
 */
public class SegregationOfDutiesPolicy {

    private static final Set<AccessTier> INCOMPATIBLE_WITH_AUDITOR = EnumSet.of(
            AccessTier.OPERATOR,
            AccessTier.MANAGER,
            AccessTier.APPROVER
    );

    /**
     * Returns {@code true} if the given tier set violates Segregation of Duties.
     */
    public boolean hasConflict(Collection<AccessTier> tiers) {
        if (tiers == null || tiers.size() < 2) {
            return false;
        }
        boolean hasAuditor = tiers.contains(AccessTier.AUDITOR);
        if (!hasAuditor) {
            return false;
        }
        return tiers.stream().anyMatch(INCOMPATIBLE_WITH_AUDITOR::contains);
    }

    /**
     * Returns {@code true} if assigning {@code candidateTier} alongside {@code existingTiers}
     * preserves Segregation of Duties.
     */
    public boolean canAssignTier(Collection<AccessTier> existingTiers, AccessTier candidateTier) {
        if (candidateTier == null) {
            return false;
        }
        EnumSet<AccessTier> combined = EnumSet.of(candidateTier);
        if (existingTiers != null) {
            combined.addAll(existingTiers);
        }
        return !hasConflict(combined);
    }

    /**
     * Throws {@link SegregationOfDutiesException} if the given tier set contains a conflict.
     */
    public void validateNoConflict(Collection<AccessTier> tiers, String context) {
        if (hasConflict(tiers)) {
            throw new SegregationOfDutiesException(
                    "Segregation of Duties violation"
                            + (context != null && !context.isBlank() ? " (" + context + ")" : "")
                            + ": AUDITOR cannot be combined with OPERATOR, MANAGER, or APPROVER. Tiers=" + tiers
            );
        }
    }
}
