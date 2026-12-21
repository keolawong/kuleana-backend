package com.kahua.tournament.service.progression;

import java.util.*;

/**
 * Pure domain models for deterministic competition progression engines
 * (SINGLE_ELIMINATION, DOUBLE_ELIMINATION, BRAZILIAN_REPECHAGE, and GROUP).
 */
public final class ProgressionModels {

    private ProgressionModels() {}

    public enum BracketSection {
        MAIN,
        WINNERS,
        LOSERS,
        REPECHAGE,
        BRONZE,
        GRAND_FINALS,
        GROUP_HEAT,
        ROUND_ROBIN
    }

    public enum BronzePolicy {
        SINGLE_BRONZE_PLAYOFF,
        DUAL_BRONZE;

        public static BronzePolicy fromString(String raw) {
            if (raw == null || raw.isBlank()) return SINGLE_BRONZE_PLAYOFF;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return SINGLE_BRONZE_PLAYOFF;
            }
        }
    }

    public enum RepechageVariant {
        TRUE_SECOND_BRAZILIAN,
        WKF_FULL_PATH_DUAL_BRONZE,
        IJF_QUARTERFINAL_DUAL_BRONZE;

        public static RepechageVariant fromString(String raw) {
            if (raw == null || raw.isBlank()) return TRUE_SECOND_BRAZILIAN;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return TRUE_SECOND_BRAZILIAN;
            }
        }
    }

    public enum GroupSubMode {
        INDIVIDUAL_HEAT,
        ROUND_ROBIN;

        public static GroupSubMode fromString(String raw) {
            if (raw == null || raw.isBlank()) return INDIVIDUAL_HEAT;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return INDIVIDUAL_HEAT;
            }
        }
    }

    public enum RankOrder {
        ASC,
        DESC;

        public static RankOrder fromString(String raw, RankOrder fallback) {
            if (raw == null || raw.isBlank()) return fallback;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return fallback;
            }
        }
    }

    public enum AttemptAggregation {
        BEST_ATTEMPT,
        CUMULATIVE;

        public static AttemptAggregation fromString(String raw) {
            if (raw == null || raw.isBlank()) return BEST_ATTEMPT;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return BEST_ATTEMPT;
            }
        }
    }

    public record BracketOptions(
        String bracketType,
        BronzePolicy bronzePolicy,
        boolean grandFinalsReset,
        RepechageVariant repechageVariant,
        int repechageMinCompetitors,
        boolean skipTrueSecondIfAlreadyMet,
        boolean dqDropsToLosers
    ) {
        public static BracketOptions defaults(String bracketType) {
            return new BracketOptions(
                bracketType != null ? bracketType : "SINGLE_ELIMINATION",
                BronzePolicy.SINGLE_BRONZE_PLAYOFF,
                true,
                RepechageVariant.TRUE_SECOND_BRAZILIAN,
                3,
                true,
                false
            );
        }
    }

    public record GroupOptions(
        GroupSubMode groupSubMode,
        RankOrder rankOrder,
        int maxAttempts,
        AttemptAggregation attemptAggregation,
        List<String> tieBreakers,
        int advanceTopK,
        double winPoints,
        double drawPoints,
        double lossPoints
    ) {
        public static GroupOptions defaults(GroupSubMode subMode, RankOrder rankOrder) {
            return new GroupOptions(
                subMode != null ? subMode : GroupSubMode.INDIVIDUAL_HEAT,
                rankOrder != null ? rankOrder : RankOrder.DESC,
                1,
                AttemptAggregation.BEST_ATTEMPT,
                List.of("NEXT_BEST_ATTEMPT", "FEWEST_PENALTIES", "MANUAL_PLAYOFF"),
                0,
                3.0,
                1.0,
                0.0
            );
        }
    }

    public record CompetitorRef(
        UUID personId,
        String fullName,
        String publicDisplayName,
        String clubOrTeam,
        int seed
    ) {}

    public static final class MatchNode {
        private UUID id;
        private BracketSection section;
        private String roundLabel;
        private int roundNumber;
        private int positionInRound;
        private int matchOrder;
        private String matchIdentifier;
        private UUID nextMatchId;
        private int nextMatchSlot;
        private UUID loserNextMatchId;
        private int loserNextMatchSlot;
        private UUID parentMatch1Id;
        private UUID parentMatch2Id;
        private UUID competitor1PersonId;
        private UUID competitor2PersonId;
        private UUID winnerPersonId;
        private UUID loserPersonId;
        private String status;
        private String placeholder1Label;
        private String placeholder2Label;
        private boolean slot1Bye;
        private boolean slot2Bye;
        private boolean winnerByDq;
        private boolean loserDq;
        private int attemptNumber;

        public MatchNode() {
            this.id = UUID.randomUUID();
            this.section = BracketSection.MAIN;
            this.status = "PENDING";
            this.attemptNumber = 1;
        }

        public MatchNode(
            UUID id,
            BracketSection section,
            String roundLabel,
            int roundNumber,
            int positionInRound,
            int matchOrder,
            String matchIdentifier
        ) {
            this.id = id != null ? id : UUID.randomUUID();
            this.section = section != null ? section : BracketSection.MAIN;
            this.roundLabel = roundLabel;
            this.roundNumber = roundNumber;
            this.positionInRound = positionInRound;
            this.matchOrder = matchOrder;
            this.matchIdentifier = matchIdentifier;
            this.status = "PENDING";
            this.attemptNumber = 1;
        }

        public UUID getId() { return id; }
        public void setId(UUID id) { this.id = id; }
        public BracketSection getSection() { return section; }
        public void setSection(BracketSection section) { this.section = section; }
        public String getRoundLabel() { return roundLabel; }
        public void setRoundLabel(String roundLabel) { this.roundLabel = roundLabel; }
        public int getRoundNumber() { return roundNumber; }
        public void setRoundNumber(int roundNumber) { this.roundNumber = roundNumber; }
        public int getPositionInRound() { return positionInRound; }
        public void setPositionInRound(int positionInRound) { this.positionInRound = positionInRound; }
        public int getMatchOrder() { return matchOrder; }
        public void setMatchOrder(int matchOrder) { this.matchOrder = matchOrder; }
        public String getMatchIdentifier() { return matchIdentifier; }
        public void setMatchIdentifier(String matchIdentifier) { this.matchIdentifier = matchIdentifier; }
        public UUID getNextMatchId() { return nextMatchId; }
        public void setNextMatchId(UUID nextMatchId) { this.nextMatchId = nextMatchId; }
        public int getNextMatchSlot() { return nextMatchSlot; }
        public void setNextMatchSlot(int nextMatchSlot) { this.nextMatchSlot = nextMatchSlot; }
        public UUID getLoserNextMatchId() { return loserNextMatchId; }
        public void setLoserNextMatchId(UUID loserNextMatchId) { this.loserNextMatchId = loserNextMatchId; }
        public int getLoserNextMatchSlot() { return loserNextMatchSlot; }
        public void setLoserNextMatchSlot(int loserNextMatchSlot) { this.loserNextMatchSlot = loserNextMatchSlot; }
        public UUID getParentMatch1Id() { return parentMatch1Id; }
        public void setParentMatch1Id(UUID parentMatch1Id) { this.parentMatch1Id = parentMatch1Id; }
        public UUID getParentMatch2Id() { return parentMatch2Id; }
        public void setParentMatch2Id(UUID parentMatch2Id) { this.parentMatch2Id = parentMatch2Id; }
        public UUID getCompetitor1PersonId() { return competitor1PersonId; }
        public void setCompetitor1PersonId(UUID competitor1PersonId) { this.competitor1PersonId = competitor1PersonId; }
        public UUID getCompetitor2PersonId() { return competitor2PersonId; }
        public void setCompetitor2PersonId(UUID competitor2PersonId) { this.competitor2PersonId = competitor2PersonId; }
        public UUID getWinnerPersonId() { return winnerPersonId; }
        public void setWinnerPersonId(UUID winnerPersonId) { this.winnerPersonId = winnerPersonId; }
        public UUID getLoserPersonId() { return loserPersonId; }
        public void setLoserPersonId(UUID loserPersonId) { this.loserPersonId = loserPersonId; }
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
        public String getPlaceholder1Label() { return placeholder1Label; }
        public void setPlaceholder1Label(String placeholder1Label) { this.placeholder1Label = placeholder1Label; }
        public String getPlaceholder2Label() { return placeholder2Label; }
        public void setPlaceholder2Label(String placeholder2Label) { this.placeholder2Label = placeholder2Label; }
        public boolean isSlot1Bye() { return slot1Bye; }
        public void setSlot1Bye(boolean slot1Bye) { this.slot1Bye = slot1Bye; }
        public boolean isSlot2Bye() { return slot2Bye; }
        public void setSlot2Bye(boolean slot2Bye) { this.slot2Bye = slot2Bye; }
        public boolean isWinnerByDq() { return winnerByDq; }
        public void setWinnerByDq(boolean winnerByDq) { this.winnerByDq = winnerByDq; }
        public boolean isLoserDq() { return loserDq; }
        public void setLoserDq(boolean loserDq) { this.loserDq = loserDq; }
        public int getAttemptNumber() { return attemptNumber; }
        public void setAttemptNumber(int attemptNumber) { this.attemptNumber = attemptNumber; }

        public boolean isTerminal() {
            return "COMPLETED".equals(status) || "BYE".equals(status) || "SKIPPED".equals(status) || "CANCELED".equals(status);
        }

        public void assignSlot(int slot, UUID personId) {
            if (slot == 1) {
                this.competitor1PersonId = personId;
            } else {
                this.competitor2PersonId = personId;
            }
        }

        public void markSlotBye(int slot) {
            if (slot == 1) {
                this.slot1Bye = true;
            } else {
                this.slot2Bye = true;
            }
        }
    }

    public record MatchFinalizationInput(
        UUID matchId,
        UUID winnerPersonId,
        boolean isDq,
        boolean isMedicalForfeit
    ) {
        public static MatchFinalizationInput normalWin(UUID matchId, UUID winnerPersonId) {
            return new MatchFinalizationInput(matchId, winnerPersonId, false, false);
        }

        public static MatchFinalizationInput dqWin(UUID matchId, UUID winnerPersonId) {
            return new MatchFinalizationInput(matchId, winnerPersonId, true, false);
        }

        public static MatchFinalizationInput medicalForfeit(UUID matchId, UUID winnerPersonId) {
            return new MatchFinalizationInput(matchId, winnerPersonId, false, true);
        }
    }

    public record PlacementResult(
        int placement,
        UUID personId,
        String label
    ) {}

    public record AdvancementOutcome(
        List<MatchNode> matches,
        List<PlacementResult> placements,
        boolean divisionComplete
    ) {}

    /**
     * Enforces the No-Tie Bracket Invariant: every finalized bracket match must declare
     * exactly one valid winner belonging to the match.
     */
    public static UUID resolveValidatedLoser(MatchNode match, UUID winnerPersonId) {
        if (winnerPersonId == null) {
            throw new IllegalArgumentException(
                "No-Tie Bracket Invariant violated: bracket match " + match.getMatchIdentifier() + " requires a non-null winner");
        }
        UUID c1 = match.getCompetitor1PersonId();
        UUID c2 = match.getCompetitor2PersonId();
        if (Objects.equals(winnerPersonId, c1)) {
            return c2;
        }
        if (Objects.equals(winnerPersonId, c2)) {
            return c1;
        }
        throw new IllegalArgumentException(
            "Winner " + winnerPersonId + " is not a participant in match " + match.getMatchIdentifier());
    }

    /**
     * Recursive BYE/withdrawal cascade resolver used across Single Elimination, Double Elimination,
     * and Brazilian Repechage whenever a feeder slot is resolved as empty (BYE or DQ non-drop)
     * or filled with a competitor.
     */
    public static void resolveByeCascade(MatchNode target, Map<UUID, MatchNode> byId) {
        if (target == null || target.isTerminal()) {
            return;
        }
        if (target.isSlot1Bye() && target.isSlot2Bye()) {
            target.setStatus("SKIPPED");
            target.setWinnerPersonId(null);
            target.setLoserPersonId(null);
            if (target.getNextMatchId() != null) {
                MatchNode next = byId.get(target.getNextMatchId());
                if (next != null) {
                    next.markSlotBye(target.getNextMatchSlot());
                    resolveByeCascade(next, byId);
                }
            }
            return;
        }
        if (target.isSlot1Bye() && target.getCompetitor2PersonId() != null) {
            target.setStatus("BYE");
            target.setWinnerPersonId(target.getCompetitor2PersonId());
            target.setLoserPersonId(null);
            if (target.getNextMatchId() != null) {
                MatchNode next = byId.get(target.getNextMatchId());
                if (next != null) {
                    next.assignSlot(target.getNextMatchSlot(), target.getWinnerPersonId());
                    resolveByeCascade(next, byId);
                }
            }
            return;
        }
        if (target.isSlot2Bye() && target.getCompetitor1PersonId() != null) {
            target.setStatus("BYE");
            target.setWinnerPersonId(target.getCompetitor1PersonId());
            target.setLoserPersonId(null);
            if (target.getNextMatchId() != null) {
                MatchNode next = byId.get(target.getNextMatchId());
                if (next != null) {
                    next.assignSlot(target.getNextMatchSlot(), target.getWinnerPersonId());
                    resolveByeCascade(next, byId);
                }
            }
            return;
        }
        if (target.getCompetitor1PersonId() != null
            && target.getCompetitor2PersonId() != null
            && "PENDING".equals(target.getStatus())) {
            target.setStatus("STAGED");
        }
    }

    public static String standardMainRoundLabel(int round, int totalRounds) {
        if (round == totalRounds) return "Final";
        if (round == totalRounds - 1) return "Semifinal";
        if (round == totalRounds - 2) return "Quarterfinal";
        return "Round " + round;
    }

    public static int nextPowerOfTwo(int n) {
        int p = 1;
        while (p < n) {
            p <<= 1;
        }
        return p;
    }

    public static int log2(int powerOfTwo) {
        return Integer.numberOfTrailingZeros(powerOfTwo);
    }
}
